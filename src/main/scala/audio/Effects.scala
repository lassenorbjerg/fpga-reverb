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
  * will become valid. Before it is full, it returns 0s.
  *
  * @param delaySamples:
  *   How many samples to delay by
  * @param params
  */
class Delay(delaySamples: Int)(implicit params: AudioParams)
    extends AudioEffect() {
  val mem = Module(new MemFifo(params.sample, delaySamples))

  val initCnt = RegInit(0.U(log2Ceil(delaySamples + 1).W))
  val filling = initCnt < delaySamples.U  // we are note filled

  mem.io.enq <> in
  when(filling) {  // wrap `out` such that we return 0s when not filled
    out.valid := true.B
    out.bits := Mux(en, 0.S, in.bits)
    when(out.fire) {
      initCnt := initCnt + 1.U
    }
  }.otherwise {
    out.valid := mem.io.deq.valid
    out.bits := Mux(en, mem.io.deq.bits, in.bits)
  }
  mem.io.deq.ready := !filling && out.ready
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

  when(in.fire && sampleToAdd.fire) {
    outValid := true.B
    outReg := added
  }.elsewhen(out.fire) {
    outValid := false.B
  }
  in.ready := !outValid && sampleToAdd.valid
  sampleToAdd.ready := !outValid && in.valid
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
  val adder = Module(new Adder)
  

  AudioEffect.connect(switches,Seq(delay,gainM,adder))
  gainM.switches.gain := alphaGainInt(alpha).U

  // We cannot use `chain` because it would overwrite the handshake for in
  // But essentially this is chaining Delay to 
  // Ideally this would be plug and play in adder
  delay.in.bits := in.bits
  adder.in.bits := in.bits
  delay.in.valid := in.valid && adder.in.ready
  adder.in.valid := in.valid && delay.in.ready
  in.ready := delay.in.ready && adder.in.ready  // both modules need to be ready

  gainM.in <> delay.out
  adder.sampleToAdd <> gainM.out

  adder.out <> out
}
