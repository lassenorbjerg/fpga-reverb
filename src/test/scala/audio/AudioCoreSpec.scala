package audio

import audio.UartUtils.uartFrameUInt
import chisel3._
import chisel3.util._
import chiseltest._
import chiseltest.experimental.expose
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers
import top.AudioCore

import scala.collection.mutable.ArrayBuffer

import AudioTestingUtils._

class AudioCoreDUT(p: AudioParams) extends AudioCore(p = p) {

  val exposed = new Bundle {
    val toBytesIn = new Bundle {
      val ready = expose(toBytes.in.ready)
      val valid = expose(toBytes.in.valid)
      val bits = expose(toBytes.in.bits)
    } // the processed sample
    val toSamplesOut = new Bundle {
      val toSamplesOutReady = expose(toSamples.out.ready)
      val toSamplesOutValid = expose(toSamples.out.valid)
      val toSamplesOutBits = expose(toSamples.out.bits)
    } // the read sample
  }
}

class AudioCoreSpec
    extends AnyFlatSpec
    with ChiselScalatestTester
    with Matchers {
  implicit val p: AudioParams =
    AudioParams.test.copy(
      sampleWidth = 16,
      sampleRate = 64,
      gainWidth = 4,
      baudRate = 256,
      clockFreq = 512,
      msDelay = 0,
      enAlwaysHigh = false // we want to test en
    )
  val timeoutMax = 100_000
  val numSamples = 128
  "AudioCore" should "en=0 waveform" in {
    // Mostly used for its waveform since AudioCore is so dynamic. (might be flawed thinking o_O)
    // And testing handshake.
    // The effects are tested independently
    test(new AudioCoreDUT(p = p))
      .withAnnotations(Seq(WriteVcdAnnotation)) { dut =>
        dut.io.rx.initSource().setSourceClock(dut.clock)
        dut.io.tx.initSink().setSinkClock(dut.clock)
        dut.io.tx.ready.poke(1.B)
        val samples =
          PcmSineSample(freqHz = 2, numSamples = 128, skipZeros = true)
        val en =
          0 // we just test that the handshake works. but the effects should not be applied.
        dut.io.sw.en.poke(en)
        val expected = Seq(0) ++ samples

        for (sample <- samples) {
          dut.io.rx.enqueueSeq(toBytesLE(sample).map(_.U))
        }
      }
  }
  "AudioCore" should "en=1 waveform" in {
    // Mostly used for its waveform since AudioCore is so dynamic. (might be flawed thinking o_O)
    // And testing handshake.
    // The effects are tested independently
    test(new AudioCoreDUT(p = p))
      .withAnnotations(Seq(WriteVcdAnnotation)) { dut =>
        dut.io.rx.initSource().setSourceClock(dut.clock)
        dut.io.tx.initSink().setSinkClock(dut.clock)
        dut.io.tx.ready.poke(1.B)
        val samples =
          PcmSineSample(freqHz = 2, numSamples = 128, skipZeros = true)
        val en =
          1 // we just test that the handshake works. but the effects should not be applied.
        dut.io.sw.en.poke(en)
        val expected = Seq(0) ++ samples

        for (sample <- samples) {
          dut.io.rx.enqueueSeq(toBytesLE(sample).map(_.U))
        }
      }
  }
}
