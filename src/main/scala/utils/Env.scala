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
  val stutterWidth: Int = 32  // idk what to base this on

/* 
Common subdivisions at 120 BPM:
• Whole note (1/1): 2,000 ms
• Half note (1/2): 1,000 ms
• Quarter note (1/4): 500 ms
• Dotted eighth note (1/8D): 375 ms
• Eighth note (1/8): 250 ms
• Sixteenth note (1/16): 125 ms
• Thirty-second note (1/32): 62.5 ms
 */

  val msDelay: Int = 500  // 1s = 1000ms
  val msStutter: Int = 250  // 1s = 1000ms
  val fileName: String = s"${msStutter}msStutter${msDelay}msComb"
}
