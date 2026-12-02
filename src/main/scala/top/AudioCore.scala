package top

import audio._
import chisel.lib.uart._
import chisel3._
import chisel3.util._
import utils.SampleHelper.msToSampleDelay
import utils.SampleHelper.saturate
import utils.SampleHelper.saturateUInt
import utils._

/** Handles what to do with the received UART bytes. And which bytes to send
  * out.
  */
class AudioCore(p: AudioParams = AudioParams.hardware) extends Module {
  implicit val params: AudioParams = p
  val io = IO(new Bundle {
    val rx = Flipped(new UartIO())
    val tx = new UartIO()
    val sw = Input(new Switches)
  })
  val en = io.sw.en.asBool || p.enAlwaysHigh.B

  val toSamples = Module(new BytesToSample(p))
  val toBytes = Module(new SamplesToBytes(p))

  toSamples.in <> Queue(io.rx, 16)
  val samples = toSamples.out

  val delaySamples: Int = msToSampleDelay(p.msDelay)
  val delayStutter: Int = msToSampleDelay(
    10
  ) // might add some fun effect when going into reverb also

  /** Have the delayed be louder than the main sample
    */
  val effect1: Stutter = Module(new Stutter)
  effect1.K := saturateUInt(
    delayStutter.U * io.sw.rest,
    Some((BigInt(1) << 20).toInt)
  )
  effect1.switches.en := io.sw.en.asBool || io.sw.stutter // have local enable as well
  effect1.switches.gain := io.sw.gain
  effect1.switches.rest := io.sw.rest
  effect1.switches.stutter := io.sw.stutter
  effect1.switches.comb := io.sw.comb

  val effect2: CombFilter = Module(
    new CombFilter(K = delaySamples)
  )
  effect2.switches.en := io.sw.en.asBool || io.sw.comb // have local enable as well
  effect2.switches.gain := io.sw.gain
  effect2.switches.rest := io.sw.rest
  effect2.switches.stutter := io.sw.stutter
  effect2.switches.comb := io.sw.comb

  val effects: Seq[AudioEffect] = Seq(
    effect1,
    effect2
  )

  val processedSample = AudioEffect.chain(toSamples.out, effects)

  toBytes.in <> processedSample
  toBytes.out <> io.tx
}
