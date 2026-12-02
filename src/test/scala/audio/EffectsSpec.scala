package audio

import chisel3._
import chisel3.util._
import chiseltest._
import firrtl.AnnotationSeq
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers
import top.AudioCore

import AudioTestingUtils._
import scala.collection.mutable.ArrayBuffer

trait AudioEffectSpec extends AnyFlatSpec with ChiselScalatestTester {
  implicit val p: AudioParams = AudioParams.test

  // Claude has written the setup and testEffect
  def setup[T <: AudioEffect](dut: T): Unit = {
    dut.in.initSource().setSourceClock(dut.clock)
    dut.out.initSink().setSinkClock(dut.clock)
    dut.switches.en.poke(1.U)
  }

  def testEffect[T <: AudioEffect](
      gen: => T,
      wave: Boolean = false
  )(body: T => Unit): Unit = {
    val annotations = if (wave) Seq(WriteVcdAnnotation) else Seq()

    test(gen).withAnnotations(annotations) { dut =>
      setup(dut)
      body(dut)
    }
  }

  def enqDeqExpect[T <: AudioEffect](
      samples: Seq[SInt],
      expected: Seq[SInt],
      dut: T
  ): Unit = {
    assert(
      samples.length == expected.length,
      "Samples and expected are not of equal length"
    )

    for ((sample, expectedSample) <- samples.zip(expected)) {
      dut.in.enqueue(sample)
      dut.out.expectDequeue(expectedSample)
    }
  }

  def dequeue[T <: AudioEffect](dut: T): BigInt = {
    dut.out.ready.poke(true.B)
    dut.out.waitForValid()
    return dut.out.bits.peekInt()
  }

  // example:
  // it should "pass" in {
  // testEffect(new AudioEffect, wave=true) { dut =>
  //      dut.in.enqueue(10.S)
  //      dut.in.expectDequeue(10.S)
  //   }
  // }
}

class SaturateSpec extends AudioEffectSpec {
  val param = AudioParams.test.copy(centerGain = false, gainWidth = 8)
  "SaturateAddGain" should "saturate max amplitude" in {
    testEffect(new SaturateAddGain(threshold = Some(p.maxAmp))(param)) { dut =>
      dut.switches.gain.poke(50.U)
      dut.in.enqueue((p.maxAmp - 20).S) // implicit gain test as well
      dut.out.expectDequeue(p.maxAmp.S)
    }
  }
  "SaturateAddGain" should "Subtract gain from negative number" in {
    testEffect(new SaturateAddGain(threshold = Some(p.maxAmp))(param)) { dut =>
      val gain = 20
      val sample = -100
      val expected = -120
      dut.switches.gain.poke(gain.U)
      dut.in.enqueue(sample.S)
      dut.out.expectDequeue(expected.S)
    }
  }
  "Saturate" should "sat input value above threshold" in {
    val threshold = 10
    testEffect(new Saturate(threshold = Some(threshold))) { dut =>
      var sample = -100
      var expected = -threshold
      dut.in.enqueue(sample.S)
      dut.out.expectDequeue(expected.S)
      sample = threshold + 10
      expected = threshold
      dut.in.enqueue(sample.S)
      dut.out.expectDequeue(expected.S)
    }
  }
}

class DelaySpec extends AudioEffectSpec {
  it should "delay samples generic" in {
    val delaySamples = 2
    testEffect(
      new Delay(delaySamples = delaySamples),
      wave = true
    ) { dut =>
      val samples =
        Seq(9, 8, 7, 6, 5, 4, 3, 2, 1) // we want to send these samples
      val samplesSInt = samples.map(
        _.S
      ) // we want to empty the delay line so we add extra empty samples
      val expected =
        samples // we expect the delay line to be emptied in the start
      val expectedSInt = expected.map(_.S)

      enqDeqExpect(samplesSInt, expectedSInt, dut)
    }
  }
  it should "delay samples explicit simple" in {
    val delaySamples = 2 // do not change
    testEffect(
      new Delay(delaySamples = delaySamples),
      wave = true
    ) { dut =>
      dut.in.enqueue(9.S)
      dut.in.enqueue(8.S)
      dut.in.enqueue(7.S)
      dut.out.expectDequeue(9.S)
      dut.in.enqueue(6.S)
      dut.out.expectDequeue(8.S)
      dut.in.enqueue(5.S)
      dut.out.expectDequeueSeq(Seq(7, 6, 5).map(_.S))
    }
  }
}

class GainSpec extends AudioEffectSpec {
  val n = 16
  val samples = PcmSineSample(freqHz = 7, numSamples = n, amp = Some(100))
  val gainDefaultZero = AudioParams.test.copy(centerGain = false, gainWidth = 4)
  assert(
    !samples.filter(_ < 0).isEmpty,
    "we want to test with negative samples as well"
  )
  "Gain" should "Set 0 gain to 0" in {
    testEffect(new Gain(None)(gainDefaultZero)) { dut =>
      enqDeqExpect(samples.map(_.S), Seq.fill(n)(0.S), dut)
    }
  }

  it should "keep sample at mid gain" in {
    testEffect(new Gain(None)(gainDefaultZero.copy(centerGain=true))) { dut =>
      dut.switches.gain.poke(0.U)
      val give = Range(-2,2)
      enqDeqExpect(give.map(_.S), give.map(_.S), dut)
    }
  }
  it should "max sample at max gain" in {
    testEffect(new Gain(None)(gainDefaultZero)) { dut => }
  }
  it should "have waveform" in {
    testEffect(new Gain(None)(gainDefaultZero), true) { dut =>
      var sample = 0
      var recv = BigInt(0)
      var wrong = 0
      var sendSamples: ArrayBuffer[Int] = ArrayBuffer()

      for (i <- Range(0, gainDefaultZero.maxGain-1)) {
        println(i)
        sample = samples(i % samples.length)
        sendSamples += sample
        dut.switches.gain.poke(i.U)
        dut.in.enqueue(sample.S)
        recv = dequeue(dut)
        if (recv.toInt != gainMock(sample, i)) { wrong += 1 }
      }
      assert(wrong == 0)
    }
  }
}

class AdderSpec extends AudioEffectSpec {

  def enqInAndAdd(dut: Adder, inData: SInt, addData: SInt): Unit = {
    dut.in.bits.poke(inData)
    dut.in.valid.poke(true.B)
    dut.sampleToAdd.bits.poke(addData)
    dut.sampleToAdd.valid.poke(true.B)
    fork
      .withRegion(Monitor) {
        while (
          (dut.in.ready
            .peek()
            .litToBoolean || dut.sampleToAdd.ready.peek().litToBoolean) == false
        ) {
          dut.clock.step(1)
        }
      }
      .joinAndStep(dut.clock)
  }
  "Adder" should "Return sample when adding 0" in {
    testEffect(new Adder) { dut =>
      dut.sampleToAdd.initSource().setSourceClock(dut.clock)

      enqInAndAdd(dut, 10.S, 0.S)
      dut.out.expectDequeue(10.S)

      enqInAndAdd(dut, 0.S, 0.S)
      dut.out.expectDequeue(0.S)

      enqInAndAdd(dut, 0.S, 10.S)
      dut.out.expectDequeue(10.S)

    }
  }
  "Adder" should "Add amplitudes of signed samples" in {
    testEffect(new Adder) { dut =>
      dut.sampleToAdd.initSource().setSourceClock(dut.clock)

      val valIns = Seq(-100, -1, 0, 1, 20, 100)
      val valAdds = Seq(-100, -20, -1, 0, 1, 2, 10, 20, 100)

      valIns.foreach(in =>
        valAdds.foreach({ add =>
          enqInAndAdd(dut, in.S, add.S)
          dut.out.expectDequeue((in + add).S)
        })
      )

    }
  }
  "Adder" should "Add amplitudes of signed samples. Explicit" in {
    testEffect(new Adder) { dut =>
      dut.sampleToAdd.initSource().setSourceClock(dut.clock)

      enqInAndAdd(dut, -100.S, -100.S)
      dut.out.expectDequeue((-200).S)
      enqInAndAdd(dut, -100.S, 100.S)
      dut.out.expectDequeue(0.S)
    }
  }
  "Adder" should "Overflow i guess" in {
    testEffect(new Adder) { dut =>
      dut.sampleToAdd.initSource().setSourceClock(dut.clock)

      enqInAndAdd(dut, p.maxSampleVal.S, 1.S)
      dut.out.expectDequeue(p.minSampleVal.S)
      enqInAndAdd(dut, -1.S, p.minSampleVal.S)
      dut.out.expectDequeue(p.maxSampleVal.S)
    }
  }
}
