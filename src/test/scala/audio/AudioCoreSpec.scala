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
  val numSamples = 128 // do not change
  val samples =
    PcmSineSample(freqHz = 2, numSamples = numSamples, skipZeros = true)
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

        val en =
          1 // we just test that the handshake works. but the effects should not be applied.
        dut.io.sw.en.poke(en)
        val expected = Seq(0) ++ samples

        for (sample <- samples) {
          dut.io.rx.enqueueSeq(toBytesLE(sample).map(_.U))
        }
      }
  }
  def rawU(x: BigInt, w: Int): UInt = (x & ((BigInt(1) << w) - 1)).U(w.W)
  "AudioCore" should "Have chain stutter->comb->saturate" in {
    val eightBit = p.copy(sampleWidth = 8)
    test(new AudioCoreDUT(p = eightBit)) { dut =>
      val samples =
        PcmSineSample(freqHz = 2, numSamples = numSamples, skipZeros = true)(
          eightBit
        )
      val stutterEnMask = (BigInt(1) << (dut.io.sw.rest.getWidth - 1))
      val combEnMask = (BigInt(1) << (dut.io.sw.rest.getWidth - 2))
      val satEnMask = (BigInt(1) << (dut.io.sw.rest.getWidth - 3))

      dut.io.rx.initSource().setSourceClock(dut.clock)
      dut.io.tx.initSink().setSinkClock(dut.clock)
      dut.io.tx.ready.poke(1.B)

      // Stage 0: Disabled
      var idx = 0
      dut.io.sw.en.poke(0.B)
      dut.io.sw.rest.poke(0.U)
      dut.io.rx.enqueue(samples(idx).U)
      dut.io.tx.expectDequeue(samples(idx).U)

      // Stage 1: Enable stutter
      idx += 1
      dut.io.sw.rest.poke(stutterEnMask.U)
      // gain is <<7 so 0x01=0x80=128
      // numSamples happen to be this. So we will use samples as enqueueSeq
      dut.io.sw.gain.poke(0x1.U)
      var zeroCount = 0
      def txFire(): Boolean = {
        dut.io.tx.fire.peekBoolean()
      }

      // for (i <- Range(0,2)) {
      //   for (sample <- samples) {
      //     dut.io.rx.enqueue(rawU(sample, 8))

      //     while (!txFire()) {
      //       dut.clock.step()
      //     }
      //     assert(txFire())
      //     if (dut.io.tx.bits.peekInt() == 0) {zeroCount += 1}
      //   }
      // }
      // assert(zeroCount > 0, "stutter did not cut output")

      // // Stage 2: Enable comb
      // dut.io.sw.rest.poke(combEnMask.U)


    }
  }
}
