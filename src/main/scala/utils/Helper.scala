package utils
import audio.AudioParams
import chisel3._
import chisel3.util._

object SampleHelper {

  /** Samples should not overflow when added. Assumes that
    *
    * @param gainedSample
    * @param threshold
    * @return
    */
  def saturate(gainedSample: SInt, threshold: Option[Int] = None)(implicit
      p: AudioParams
  ): SInt = {
    val thresholdInt: Int = threshold.getOrElse(p.maxAmp)
    val saturatedSample: SInt = Wire(SInt(gainedSample.getWidth.W))
    when(gainedSample >= thresholdInt.S) {
      saturatedSample := thresholdInt.S
    }.elsewhen(gainedSample <= (-thresholdInt).S) {
      saturatedSample := (-thresholdInt).S
    }.otherwise {
      saturatedSample := gainedSample
    }
    saturatedSample
  }

  /** Samples should not overflow when added. Assumes that
    *
    * @param gainedSample
    * @param threshold
    * @return
    */
  def saturateUInt(in: UInt, threshold: Option[Int] = None)(implicit
      p: AudioParams
  ): UInt = {
    val thresholdInt: Int = threshold.getOrElse(p.maxAmp)
    val saturated: UInt = Wire(UInt(in.getWidth.W))
    when(in >= thresholdInt.U) {
      saturated := thresholdInt.U
    }.otherwise {
      saturated := in
    }
    saturated
  }

  def msToSampleDelay(ms: Int)(implicit p: AudioParams): Int = {
    require(ms >= 0, "requires ms >= 0")
    // sampleRate: samples/s
    // ms: s/1000
    //
    // sampleRate * ms * 1000 = sample delay
    // samples/s * s/1000 * 1000 = samples
    if (ms == 0) {
      return 1
    }
    return p.sampleRate * ms * 1000
  }

  /** https://stackoverflow.com/questions/72354549/how-to-set-the-gain-of-16-bit-pcm-samples-without-using-floating-point-math
    *
    *   1. Upcast the volume and 16-bit sample to 32-bit integers.
    *   2. Multiply them as if they were regular integers.
    *   3. Bitshift the product to the right by 15 bits.
    *
    * AI adapted it to hw
    *
    * THis was my attempt: val volume = Wire(SInt((p.sampleWidth * 2).W)) val
    * upSamp = Wire(SInt((p.sampleWidth * 2).W)) volume := gain.zext upSamp :=
    * sample (volume * upSamp) >> (p.sampleWidth - 1)
    *
    * @param sample
    * @param gain
    * @return
    */
  def gainer(sample: SInt, gain: UInt)(implicit p: AudioParams): SInt = {
    val prod = sample * gain.zext // sw + gw + 1 bits
    val scaled = prod >> (p.gainWidth - 1) // unity = 1 << (gw-1)
    val maxV = ((1 << (p.sampleWidth - 1)) - 1).S
    val minV = (-(1 << (p.sampleWidth - 1))).S
    Mux(scaled > maxV, maxV, Mux(scaled < minV, minV, scaled))(
      p.sampleWidth - 1,
      0
    ).asSInt
  }

  def alphaGainInt(alpha: Option[Double])(implicit p: AudioParams): Int = {
    val alphaFloat: Double = alpha.getOrElse(1.0)
    require(alphaFloat <= 1.0, "alpha must be <= 1")
    require(alphaFloat >= 0.0, "alpha must be >= 0")
    val alphaInt: Int = math.ceil(alphaFloat * p.maxGain.toFloat).toInt
    alphaInt
  }
}
