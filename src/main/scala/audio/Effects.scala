package audio

import chisel.lib.fifo._
import chisel3._
import chisel3.util._
import utils.SampleHelper.alphaGainInt
import utils.SampleHelper.gainer
import utils.SampleHelper.saturate
import utils._

import util._

/** Used as a baseline of how an effect should behave
  *
  * @param threshold
  * @param params
  */
class SaturateAddGain(threshold: Option[Int] = None)(implicit
    params: AudioParams
) extends StartDoneEffect() {

  val isNeg = sampleIn(sampleIn.getWidth - 1)
  val gainedSample = // check if sample is negative, then we subtract otherwise add
    // Use widening arithmetic
    Mux(isNeg, sampleIn -& gainIn.asSInt, sampleIn +& gainIn.asSInt)

  val saturatedSample = saturate(gainedSample, threshold)

  oneCycleStartDoneHandshake(saturatedSample)
}

/** Used as a baseline of how an effect should behave
  *
  * @param threshold
  * @param params
  */
class Saturate(threshold: Option[Int] = None)(implicit params: AudioParams)
    extends StartDoneEffect() {

  val saturatedSample = saturate(sampleIn, threshold)

  oneCycleStartDoneHandshake(saturatedSample)
}

/** Will consume inputs until FIFO has been filled up. When it is full `out`
  * will become valid.
  *
  * @param delaySamples:
  *   How many samples to delay by
  * @param params
  */
class Delay(delaySamples: Int)(implicit params: AudioParams)
    extends AudioEffect() {
  val mem = Module(new MemFifo(params.sample, delaySamples))
  mem.io.enq <> in
  out <> mem.io.deq
}

class Gain(threshold: Option[Int])(implicit params: AudioParams)
    extends StartDoneEffect() {

  val gainedSample = WireDefault(0.S(params.sampleWidth.W))
  val processedSample = WireDefault(0.S(params.sampleWidth.W))
  gainedSample := gainer(sampleIn, gainIn)

  if (threshold.isDefined) {
    processedSample := saturate(gainedSample, threshold)
  } else {
    processedSample := gainedSample
  }

  oneCycleStartDoneHandshake(processedSample)
}

class Adder(implicit params: AudioParams) extends AudioEffect {
  val sampleToAdd = IO(Flipped(DecoupledIO(params.sample)))

  val outReg = RegInit(0.S(params.sampleWidth.W))
  val outValid = RegInit(false.B)

  val toAdd = Mux(en, sampleToAdd.bits, 0.S)
  val added = in.bits + toAdd

  when(in.fire && sampleToAdd.fire && !outValid) {
    outValid := true.B
    outReg := added
  }.otherwise {
    outValid := false.B
  }
  in.ready := !outValid
  sampleToAdd.ready := !outValid
  out.valid := outValid
  out.bits := outReg
}

/** Add a delayed https://en.wikipedia.org/wiki/Comb_filter
  *
  * ```
  *           <-K->       alpha
  *       *->[Delay]->[Gain]-*
  *       |                  |
  *       |                 \ /
  * x[n] -*---------------->(+)--> y[n]
  * ```
  *
  * @param K:
  *   How many sample to delay by
  * @param alpha:
  *   Scaling factor 0-1. 1 is setting gain to max. 0 is muting. 0.5 should
  *   return sample Delayed sample is multiplied by this (fixed point).
  * @param params
  */
class CombFilter(K: Int, alpha: Option[Double] = None)(implicit
    params: AudioParams
) extends AudioEffect {


  val delay = Module(new Delay(K))

  val gainM = Module(new Gain(threshold = Some(params.maxGain)))
  val delayChain = AudioEffect.chain(in, Seq(delay, gainM), en = en)
  val adder = Module(new Adder)
  
  AudioEffect.connect(switches,Seq(delay,gainM,adder))

  gainM.switches.gain := alphaGainInt(alpha).U


  adder.in <> in
  adder.sampleToAdd <> delayChain

  adder.out <> out
}
