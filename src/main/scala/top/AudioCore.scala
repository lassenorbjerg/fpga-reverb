package top

import audio._
import chisel.lib.uart._
import chisel3._
import chisel3.util._
import utils.SampleHelper.msToSampleDelay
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
  )

  /** Have the delayed be louder than the main sample
    */
  val effect1: Stutter = Module(
    new Stutter()
  )
  effect1.K := io.sw.gain << 7 // gain=0x1~3ms, gain=0xff~700ms
  effect1.switches.en := io.sw.en.asBool || io.sw.rest(
    0
  ) // have local enable as well
  effect1.switches.gain := io.sw.gain
  effect1.switches.rest := io.sw.rest

  val effect2: CombFilter = Module(
    new CombFilter(K = delaySamples, alpha = Some(0.4))
  )
  effect2.switches.en := io.sw.en.asBool || io.sw.rest(
    1
  ) // have local enable as well
  effect2.switches.gain := io.sw.gain
  effect2.switches.rest := io.sw.rest
  val effect3: Saturate = Module(
    new Saturate(threshold = Some(params.maxAmp))
  )
  effect3.switches.en := io.sw.en.asBool || io.sw.rest(
    2
  ) // have local enable as well
  effect3.switches.gain := io.sw.gain
  effect3.switches.rest := io.sw.rest

  val effects: Seq[AudioEffect] = Seq(
    effect1,
    effect2,
    effect3
  )

  val processedSample = AudioEffect.chain(toSamples.out, effects)

  toBytes.in <> processedSample
  toBytes.out <> io.tx
}
