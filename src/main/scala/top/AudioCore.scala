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

  /** Have the delayed be louder than the main sample
    */
  val effect1: CombFilter = Module(
    new CombFilter(K = delaySamples, alpha = Some(0.75))
  )

  val effects: Seq[AudioEffect] = Seq(
    effect1
  )

  AudioEffect.connect(io.sw, effects)
  val processedSample = AudioEffect.chain(toSamples.out, effects, en)

  toBytes.in <> processedSample
  toBytes.out <> io.tx
}
