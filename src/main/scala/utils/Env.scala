package utils

import audio.AudioParams
import chisel3._
import chisel3.util._

object Board {
  val clockFreq: Int = 100_000_000 // 100MHz
  val amntSwitches: Int = 16

}

/** Defaults for widths. As well as useful constants.
  */
object Env {
  val sampleWidth: Int = 16 // bits per PCM sample
  val gainWidth: Int = 8 // SInt

  val BaudRate: Int = 921_600 // bits/s
  val sampleRate: Int = 44_100 // Hz
  val stutterWidth: Int = 32 // idk what to base this on

  val msDelay: Int = 300 // 1s = 1000ms
  val fileName: String = "stutterSwitch"
}
