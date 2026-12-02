package audio

import chisel3._
import chisel3.util._
import chiseltest._
import firrtl.AnnotationSeq
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers
import top.AudioCore
import utils.SampleHelper.alphaGainInt

import scala.collection.mutable.ArrayBuffer

import AudioTestingUtils._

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
  "Delay" should "delay samples generic" in {
    val delaySamples = 2
    testEffect(
      new Delay(delaySamples = delaySamples),
      wave = true
    ) { dut =>
      val emptySamples = Seq.fill(delaySamples)(0)
      val samples =
        Seq(9, 8, 7, 6, 5, 4, 3, 2, 1) // we want to send these samples
      val samplesSInt = (samples ++ emptySamples).map(
        _.S
      ) // we want to empty the delay line so we add extra empty samples
      val expected =
        emptySamples ++ samples // we expect the delay line to be emptied in the start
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
      dut.out.expectDequeue(0.S)
      dut.in.enqueue(8.S)
      dut.out.expectDequeue(0.S)
      dut.in.enqueue(7.S)
      dut.out.expectDequeue(9.S)
      dut.in.enqueue(6.S)
      dut.out.expectDequeue(8.S)
      dut.in.enqueue(5.S)
      dut.out.expectDequeue(7.S)
      dut.in.enqueue(0.S)
      dut.out.expectDequeue(6.S)
      dut.in.enqueue(0.S)
      dut.out.expectDequeue(5.S)
      dut.in.enqueue(0.S)
      dut.out.expectDequeue(0.S)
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
    testEffect(new Gain(None)(gainDefaultZero.copy(centerGain = true)), true) {
      dut =>
        dut.switches.gain.poke(0.U)
        enqDeqExpect(samples.map(_.S), samples.map(_.S), dut)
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

      for (i <- Range(0, gainDefaultZero.maxGain - 1)) {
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
  it should "Stall when both inputs are not valid" in {
    testEffect(new Adder, true) { dut =>
      dut.sampleToAdd.initSource().setSourceClock(dut.clock)

      val sampleToAdd = 20
      val sample = 10

      dut.sampleToAdd.valid.poke(0.B)
      dut.sampleToAdd.bits.poke(sampleToAdd.S)
      dut.in.valid.poke(0.B)
      dut.in.bits.poke(sample.S)
      dut.out.ready.poke(1.B)

      dut.out.valid.expect(0.B)
      dut.clock.step()
      dut.out.valid.expect(0.B)

      dut.in.valid.poke(1.B)
      for (i <- Range(0, 20)) { dut.clock.step(); dut.out.valid.expect(0.B) }

      dut.sampleToAdd.valid.poke(1.B)
      dut.clock.step()
      dut.out.valid.expect(1.B)
      dut.out.bits.expect((sampleToAdd + sample).S)

    }
  }
}

class CombFilterSpec extends AudioEffectSpec {
  val n = 16
  val samples = PcmSineSample(freqHz = 7, numSamples = n, amp = Some(100))

  def helperChecker(currentSample: Int, prevSample: Int)(implicit
      p: AudioParams
  ): BigInt = {
    currentSample + prevSample
  }

  /** @param checker:
    *   (Int, Int) => BigInt // the reference calculation
    *   (currentSample,prevSample). e.g previousSample+currentSample
    */
  def helper(dut: CombFilter, checker: (Int, Int) => BigInt): Unit = {
    var sampleIdx = 0
    var prevSample = 0
    var currentSample = samples(sampleIdx)
    var recv = BigInt(0)
    var wrong = 0
    samples.foreach({ sample =>
      dut.in.enqueue(currentSample.S)
      sampleIdx += 1
      recv = dequeue(dut)
      if (recv != checker(currentSample, prevSample)) {
        wrong += 1
        if (wrong == 1) { println("recv != expected") }
        println(s"$recv != ${checker(currentSample, prevSample)}")
      }
      prevSample = samples(sampleIdx - 1)
      if (sampleIdx == samples.length) {
        currentSample = 0
      } else {
        currentSample = samples(sampleIdx)
      }
    })
    assert(wrong == 0)
  }

  "alphaGainInt" should "Setting alpha to 0.5 should give a centered gain." in {
    assert(alphaGainInt(Some(0.5)) == p.gainMSB)
    assert(gainMock(10, alphaGainInt(Some(0.5))) == 10)
  }
  "Comb Filter" should "add K=1 delayed sample unaltered to current" in {
    testEffect(new CombFilter(K = 1, alpha = Some(0.5)), true) { dut =>
      helper(dut, helperChecker)
    }
  }
  "Comb Filter" should "add K=10 delayed sample unaltered to current not after 10 samples" in {
    testEffect(new CombFilter(K = 10, alpha = Some(0.5)), true) { dut =>
      helper(dut, helperChecker)
    }
  }
  "Comb Filter" should "sanity check" in {
    testEffect(new CombFilter(K = 1, alpha = Some(0.5)), true) { dut =>
      dut.in.valid.poke(1.B)
      dut.out.ready.poke(0.B)
      dut.in.bits.poke(10.S)
      while (!dut.in.ready.peekBoolean()) { dut.clock.step() }
      dut.in.valid.poke(0.B)
      dut.out.ready.poke(1.B)
      while (!dut.out.valid.peekBoolean()) { dut.clock.step() }
      dut.out.ready.poke(0.B)
      dut.out.bits.expect(10.S)

    }
  }
}
