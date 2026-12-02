# Development log

Iteration notes from 0.1.0 onward. Raw material for the report (see [report/report.md](../report/report.md)).

## Glossary

| Term   | Alias | Definition                                                                                           |
| ------ | ----- | ---------------------------------------------------------------------------------------------------- |
| Host   | PC    | The pc with connections to a microphone and a speaker. Sends data through UART.                      |
| Device | FPGA  | The FPGA receiving the raw audio. It processes the audio and sends it back to the host through UART. |
|        |       |                                                                                                      |

# 0.5.1 - FPGA stutter

Will connect the rest buttons to it. Should we be ballsy and connect it in series with the comb?

I will set 3 en. 1 global. 1 for comb. 1 for stutter.

Should it then be `stutter -> comb` or `comb -> stutter`?
- do `stutter -> comb` since we can turn them off individually. this adds more value

The rest(0) switch is for stutter
The rest(1) switch is for comb

# 0.5.0 - Stutter

Almost did TDD. 

It seems to work.

# 0.4.3 - Synth

First make it in audioCore.

There was an error in ms to samples conversion. 

Trying it with 500ms delay now.


It works with the delay. But the gain switches seem to not be overridden in comb filter. This is fine ig.
Ah. Because I did not override it at all.

# 0.4.2 - Comb filter

Adder
- Effect chain
  - Delay by K samples
  - Gain
- Src sample

I need to add a way to give a fractional alpha
- Might not need a big focus
  - We just half it for now

I guess gain negative does not do anything
- it needs to divide

https://stackoverflow.com/questions/72354549/how-to-set-the-gain-of-16-bit-pcm-samples-without-using-floating-point-math
Found this way to gain
```
G = gain << (2*samplewid-gain.w)
S =Sample << samplewid
G*S >> (samplewid-1)
```

Idk how to test it properly.

I don't have time to learn about this in depth. 

in becomes valid. then nothing happens
- adder.out valid never gets set
  - depends on
    - in.fire
      - gets deasserted early because ready always high
    - sampletoadd.fire
      - 
    - !outvalid

# 0.4.1 - Adder (FIR)

This is OOP after all. So we might as well make individual components.

We want to have a fir where we can input two samples and then they are added

Oh yeah we can run the chain on w/e we want. Does't have to be all of them

- Comb filter will have an adder
- so adder will be given two samples each
  - one of them put through a chain
    1. Delay
    2. Gain(saturate: maxAmp(??))
  - Second will just be the raw sample

The adder itself
- just sampleIn1 plus sampleIn2 i guess
  - How would I do that deriving from AudioEffect?
    - If I just add an io field `in2`

Probably need to add `sampleToAdd` as IO.
- We flip it

Tests pass. Easy

# 0.4.0 - Create Comb filter

We need an actual amplifier.
- 10**(x/10)
- ig dB does not matter
we want to multiply our gain switches with the sample
- what is max value?
  - 8 bit signed
  - max(127)
  - min(-128)
  - I guess we do literally just multiply and saturate

Yep. Done with that now. Let's move on to comb filter i.e. we make an adder? Taking two effect chains.

Comb filter ref: https://en.wikipedia.org/wiki/Comb_filter

`y[n] = x[n] + ax[n-K]`
- Where K is delay length (in samples)
- `a` is a scaling factor


# 0.3.2 - Create intentional Delay

The playback was slightly distorted (see saturation video).
Will readd queue for the constructed rx bytes.
For now would rather have (unintentional) delay than distorted audio.

Added a kinda macro for the start done handshake. We probably want to have dynamic delay. Therefore it was removed from the AudioParams.

The delay came out beautifully simple. Literally one line and then handshake.

```scala
// in=sampleIn, n=delaySamples, resetData=0.S, en=start
val shiftReg = ShiftRegister(sampleIn, delaySamples, 0.S, start)
oneCycleStartDoneHandshake(shiftReg)
```

As usual most of the effort was spent on tests.
Created an amazing trait that all the effects can use.
- It has setup for the source and sink
- It allows you to enqueue and dequeue expect a pair of sequences
  - we love
  - there was some debugging because
  ```
  enqueueSeq(samples)
  dequeueSeq(samples)
  ```
  were always stalling due to the processed sample not being consumed
  - and now we have the lovely `enqDeqExpect`

I added ability to skip zeros in pcmsinewave sample. Not actually used. but i like that it is there now.

We assume that start and done cannot both be set
- Was set to
  - `in.ready := !busy || !validReg`
- Which means we can be ready for input while we are busy
  - In future this is desired
  - current implementation works under the assumption that we do not accept new input when we are busy
    - Note that this is per audioEffect and not for the whole chain
- Made it  `&& ` instead

I definitely need to do syncReadMem
- It is running out of heap space

Spent some more time on tests. Now it is even nicer.

ADded an enable to the effects
- it triggers in each effect just passing through the unaltered sample, so the effects do not suddenly drop samples
- Added AudioParam that allows you to always set en high

Used MemFifo
- Used from ip contributions 
- Works
- Had to allow the audioeffects to just connect to the decoupled io of the memfifo
  - makes life easier honestly
    - > Maybe I should actually just have it be decoupledIO instead of start done

## back of envelope calcs:


# 0.3.1 - Remove Delay

Made it use the chain. And created a simple saturate effect.

It currently never sends any tx output. 
Made generic test for Top to create waveform of.
Investigating it through the waveforms
- Immediate cause is improper handshaking in AudioEffect
- gain.in.ready is high and accepts one input and then never becomes high again
  - depends on emptyIn
    - only gets set true during gain.out.fire
      - depends on toBytes.in.ready
        - always high
      - depends on gain.out.valid
        - always low
          - depends on gain.processingDone
            - always high
          - depends on gain.fullOut
            - always low
              - never gets set to True

I should make an FSM for it...
- Might not be necessary. I guess we just expect the contract to set processingDone low when it is invalid
  - It should be set false 

There is an error in AudioCoreSpec.
- Likely because the tx assert does not have start and stop bit
  - Nvm. the uart module abstracts this

It is failing at 3rd rising edge
- what does rx read?
  - 0
    - I guess we should wait
      - can we look for the handshake?
comment assert and look at waveform for now
- tx.bits does not get set

![alt text](docs/image-2.png)

It just gets stuck at some value. But valid and ready are still set?

I guess the abstraction makes things harder. probably just go back to checking tx in and out and make a helper function for things  

The audiocore is producing first part of sample - rest 0s
- should be `01101010 01101101`
- is        `01100000 00000000`

works but is delayed now
- fix in test
  - find out how to check the handshake
    - maybe preliminary signals / just handshake

Rewrote AudioEffects
- Now it is delayed
- It is still stalling with the 0x6000
That is the saturation lol
Implementation works but test was wrong 

Ok. So implementation was slightly wrong because it double sent samples. Therefore first 0s were doubly sent. Therefore the delay.
- rework of handshake in audioeffects was done
- subclasses set done and start work when start is high

>  * Contract:
>  *   - Begin processing the sample when `start` pulses
>  *   - Pulse `done` high when processing is done
>  *   - sampleIn will have a valid sample when `start` is high
>  *   - sampleOut should be valid when `done` is high
>  *   - done=1 && start=1 is not allowed

This forced me to delay by a cycle. There are ways probably to have it be one cycle. But for now it is fine. It just needs to work.

The saturate effect just does this then
```
  val doneReg = RegInit(false.B)

  when(start) {
    doneReg := 1.B
    sampleOut := saturatedSample
  }.otherwise {
    done := 0.B
  }
  done := doneReg
```

I did synthesize it before changing handshake and it was distorted. Will probably have to add the queues again.

# 0.3.0 - Create Delay*

In a way we did create the delay. Although unintentional.

Everything was rewritten. Now we have some structure again.

- Created different packages
  - audio
    - The effects and sample handling
  - serial
    - UART
  - top
    - Putting all the things together
    - The top of tops is called `Top`
  - utils
    - Env variables for whole project
    - Other util functionality
- Created test for sample conversion
- Setup testing utils
- Restructured README to only contain relevant information
- Began restructuring report

![alt text](docs/image.png)
![alt text](docs/image-1.png)

## Envelope delay calcs
$$Baud = 921_600 \approx 10^6 b/s$$
$$clock = 100*10^6 Hz$$
$$SampleRate = 48_000 Hz$$
clock freq is 100 times the baud


Let's work backwards in terms of the contract with output.
tx sends out at 1/100 of clock rate. We therefore essentially send a bit every 100 cycles.
- The bits we send represent a byte (8N1=10bits)
- The byte represents a 16-bit sample (2 bytes)
- We need a sample 48000 times per second
- Which means we need send out `48000*2=96000` bytes per second
- So `96000*10=960000` bits per second



We need to get the rx bits to a Byte

We can expose toBytes.in to see which sample we get when it is processed.

# 0.2.0 - Create report and follow goals again

Report has been started. It has given structure and an overview. Can be found at
[`report/report.md`](report/report.md)


# 0.1.4 - Increasing BAUD rate of port (Left open for later if there is time)

Baud rate can be changed for a port.

1. Open device manger
2. Go to ports (COM & LPT)
3. Right click USB Serial Port
4. Properties
5. Port settings
6. Bits per second
7. Set to 921600

```
python .\scripts\serial_send.py COM4 -b 921600 --recv play
```

> [!warning] Some machines do not allow a baud rate of 921600.
> The bit depth and sample rate can be lowered instead (`sampleWidth` and `sampleRate` in
> [`Env.scala`](src/main/scala/utils/Env.scala)), but the audio is then noticeably less clear.

## Debugging the UART

`scripts/uart_debug.py` checks the link itself rather than the audio going
over it. It defaults to the baud rate it reads back out of `EchoDemo.v`, so it
cannot silently test at the wrong rate.

```
python scripts/uart_debug.py --mode check          # framing maths, no board needed
python scripts/uart_debug.py COM4                  # echo test + diagnosis
python scripts/uart_debug.py COM4 --mode sweep     # which baud is the bitstream using?
python scripts/uart_debug.py COM4 --mode framing   # stop-bit / parity mismatch
python scripts/uart_debug.py COM4 --mode monitor --seconds 5 --send
python scripts/uart_debug.py COM4 --mode monitor --hold    # record while SPACE is held
python scripts/uart_debug.py --loop                # exercise the script, no board
```

At 100 MHz and 921600 baud the divider lands on 109 cycles per bit, so the
FPGA actually runs at 917,431 baud (-0.45%). That costs 4.3% of a bit cell by
the stop bit, against a 50% budget -- fine, but it is the first thing to check
when bytes start arriving corrupted in their high bits.

# 0.1.3* - ~~Registering FPGA as a usb device ~~ CANCELLED

https://github.com/WangXuan95/FPGA-USB-Device

It has been added as a submodule.

The [USB Audio top](FPGA-USB-Device/RTL/usb_class/usb_audio_top.v) will be used.

It requires 60MHz clock :/

Clocking guide: https://docs.amd.com/v/u/en-US/ug472_7Series_Clocking

> The USB audio device implements speaker + microphone. The file hierarchy is as follows. Please add these files to the FPGA project, compile and program it to the FPGA.
> - RTL/fpga_examples/**fpga_top_usb_audio.v**
>   - RTL/usb_class/**usb_audio_top.v**
>     - RTL/usbfs_core/**usbfs_core_top.v**
>       - Other .v files in RTL/usbfs_core/

# 0.1.2 - Use file instead of microphone

Send an audio file through uart and build the file from response.

Start receive = 8'11111111 8'00000000
Stop receive = 8'11111111 8'00000000

Start and stop are the same, and `FF 00` is common inside 16-bit audio, so the host escapes every
`FF` byte in the file as `FF FF`. Inside a frame `FF FF` is one data byte `FF` and `FF 00` is stop.
The echo design returns the bytes unchanged, so the escaping survives the round trip.

```
FF 00 | file bytes, each FF sent as FF FF | FF 00
```

```sh
python scripts/serial_file.py COM3 audio.wav               # send file, save what comes back
python scripts/serial_file.py COM3 --recv-only             # only wait for a file
python scripts/serial_file.py --no-serial audio.wav        # loopback test, no board
```

Received files are saved in `scripts/received_file/`.


# 0.1.1 - Increasing Baud rate

Same as 0.1.0 but with a baud rate of 320_000.

USB baud rate is not easily changeable.

# 0.1.0 - Sending and receiving audio

This is the first iteration of the design.

Here we just want host sending input through UART.
Device sending it back unaltered through UART.

## Hardware Specification (Device)
### Inputs

The host sends microphone data through UART
- PCM samples as UART bytes
  - 8 bits + 2 (start,stop)

### Outputs

The host receives data through UART
- Unaltered PCM input
  - Same format as input

### Clock and reset behavior

- One clock cycle delay?
  - Save in register, might be needed
  - The baud rate vs global clock muddies what this delay means
- Reset resets the UART handshake

### Data widths and numeric formats

- pcm data will be uint8

### Latency and throughput

- Should not notice a delay when audio is playing back

### Memory requirements

- BRAM is not used in this iteration. One layer buffer might be all that is needed
- Possibly big enough to have one sample block

### Error and corner-case behavior

- Dropping samples
- Clipping
- Distorted playback

### Target

- Basys3 FPGA board

## Microarchitecture Design

### Modules

- UART Send module (serialSend)
- UART Receive module (serialRecv)

For 0.1.0 we connect them directly
```
serialSend.bits := serialRecv.bits
```

### Protocols

Interfaces using ready/valid, buses, or custom protocols

- UART Protocol
  - serialSend
  - serialRecv

### Memory Placement and Type

- UART uses registers to match clock speed with baud rate

### FSMD

![alt text](figures/fsmd0_1_0.drawio.svg)

### Area Estimation

- Tx
  - 10 bits for Tx shift reg
  - counter reg is 20 bits
  - bits reg is 4 bits
  - 2x equality (20.w+4.w)
  - 1x not (4)
  - 1x and (1w&1w)
  - 1 x right shift (10.w)
  - 1 x adder (4.w)
- Rx
  - Similar to Tx

#### Rough estimate
- eq = ceil(60 / 6) +  ceil(12 / 6) = 12
- not = 1
- and = 1
- right shift = ceil(30 / 6) = 5
- adder = 2
- 12+1+1+5+2 = 21 6LUT

- total: ~50 6LUT (RX has more than Tx)
- 80 x dff (RX has more than Tx)

### Latency Estimation

Assuming one baud cycle.

## Chisel File Structure

```
fpga-reverb/
├── build.sbt
├── project/
│   ├── build.properties
├── scripts/
│   ├── requirements.txt
│   ├── serial_file.py
│   ├── serial_recv.py
│   ├── serial_send.py
│   └── uart_debug.py
├── src/
│   ├── main/
│   │   └── scala/
│   │       └── serial/
│   │           ├── serialSend.scala
│   │           └── serialRecv.scala
│   └── test/
│       └── scala/
│           └── serial/
│               ├── serialSendSpec.scala
│               └── serialRecvSpec.scala
├── Basys3_Master.xdc
└── README.md
```

### build.properties

```
sbt.version = 1.13.0
```

## Implement in Chisel

Development notes are added here

Audio is very distorted. Baud rate is the bottle neck



## Tests

### serialRecvSpec

- UART host sender needs to be mocked (senderMock)
- Are the values from senderMock set in 

### serialSendSpec



## Synthesize to Hardware

Vivado will be used.




# Backlog


## Test Setup

> [!note] Inspired by a note from Emad Jacob Maroun
> ![alt text](figures/test_setup_sketch.png)
> 
> **BB is `bærbar` (laptop). UD is out.**

- Split the FPGA into
  - DSP
    - Here it would maybe just be a counter to simulate processing
  - Input buffer
    - BAUD rate write speed
    - Clock speed read?
  - Output buffer
    - 
- When the input buffer is full
  - Advance the clock
  - DSP reads from input buffer
- DSP sends processed audio to output buffer
> I am a bit unsure about this last part
- When output buffer is full
  - Send output to laptop through UART
- Can simply test that input matches output
  - But predictably delayed










___

