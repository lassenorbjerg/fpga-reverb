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
  * Written by AI
  *
  * @param delaySamples:
  *   How many samples to delay by
  * @param params
  */
class Delay(K: Int)(implicit params: AudioParams) extends AudioEffect() {
  require(K >= 1)
  val buf = SyncReadMem(K, params.sample, SyncReadMem.ReadFirst)
  val ptr = RegInit(0.U(log2Up(K).W))
  val primed = RegInit(false.B) //  true once K samples have been written
  val pending =
    RegNext(in.fire, false.B) // read data request arrives next cycle
  val wasPrim = RegNext(primed)
  val dry = RegEnable(in.bits, in.fire) // we save the sample when fire
  val outReg = Reg(params.sample)
  val validReg = RegInit(false.B)

  in.ready := !validReg && !pending // one sample in flight at a time
  val rd = buf.read(ptr, in.fire)
  when(in.fire) {
    buf.write(ptr, in.bits)
    ptr := Mux(ptr === (K - 1).U, 0.U, ptr + 1.U)
    when(ptr === (K - 1).U) { primed := true.B }
  }
  when(pending) {
    outReg := Mux(en, Mux(wasPrim, rd, 0.S), dry)
    validReg := true.B
  }.elsewhen(out.fire) { validReg := false.B }

  out.valid := validReg
  out.bits := outReg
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

/** Simplified by AI
  *
  * @param params
  */
class Adder(implicit params: AudioParams) extends AudioEffect {
  val sampleToAdd = IO(Flipped(DecoupledIO(params.sample)))

  val a = Queue(in, 1)
  val b = Queue(sampleToAdd, 1)

  out.valid := a.valid && b.valid
  out.bits := saturate(
    a.bits +& Mux(en, b.bits, 0.S),
    Some(params.maxSampleVal)
  )

  a.ready := out.fire
  b.ready := out.fire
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

  val gainM = Module(new Gain(threshold = Some(params.maxSampleVal)))
  val adder = Module(new Adder)

  AudioEffect.connect(switches, Seq(delay, adder))
  if (alpha.isEmpty) {
    gainM.switches <> switches
  } else {
    val g = alphaGainInt(alpha)
    if (params.centerGain) {
      gainM.switches.gain := (g ^ params.gainMSB).U
    } else {
      gainM.switches.gain := (g).U
    }
    gainM.switches.en := switches.en
    gainM.switches.rest := switches.rest
  }

  // We cannot use `chain` because it would overwrite the handshake for in
  // But essentially this is chaining Delay to
  // Ideally this would be plug and play in adder
  delay.in.bits := in.bits
  adder.in.bits := in.bits
  delay.in.valid := in.valid && adder.in.ready
  adder.in.valid := in.valid && delay.in.ready
  in.ready := delay.in.ready && adder.in.ready // both modules need to be ready

  gainM.in <> delay.out
  adder.sampleToAdd <> gainM.out

  adder.out <> out
}

/** Sends out a 0 every K samples for K samples.
  *
  * @param p
  */
class Stutter(implicit val p: AudioParams) extends StartDoneEffect {
  val K = IO(Input(UInt(p.stutterWidth.W)))

  /** We reset this to K whenever we switch playing
    */
  val cntr = RegInit(0.U(K.getWidth.W))

  /** If false we are cutting playback
    */
  val playing = RegInit(1.B)

  when(start) {
    when(cntr === K - 1.U) {
      cntr := 0.U
      playing := !playing
    }.otherwise {
      cntr := cntr + 1.U
    }
  }

  oneCycleStartDoneHandshake(Mux(playing, sampleIn, 0.S))

}
