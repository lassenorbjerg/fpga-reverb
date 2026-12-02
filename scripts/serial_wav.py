#!/usr/bin/env python3
"""
Created by Claude Opus 5.5

Send a .wav file through the FPGA effect chain and save the processed result
as a new .wav.

Unlike serial_file.py (byte-exact echo with FF 00 framing), this sends *only
raw PCM samples*, exactly the stream the FPGA expects:

    signed 16-bit, little-endian, mono, at the FPGA sample rate

The FPGA turns every sample in into exactly one sample out, so the host knows
how many bytes to expect back and needs no start/stop markers.  The WAV header
is never sent; a fresh header is written around the received samples.

What the script does for you
----------------------------
* Downmixes stereo (or more channels) to mono.
* Converts 8/16/24/32-bit input to 16-bit.
* Resamples (linear interpolation) to --rate if the file's rate differs.
* Appends --tail ms of silence so delayed/reverb output still inside the
  FPGA's buffers gets pushed out (the Delay holds msDelay = 500 ms).

Notes
-----
* The FPGA's delay line keeps its contents between runs, so the first
  msDelay of output may contain the end of the previous file.  Send a short
  silent file first, or reset the board, if that matters.
* BytesToSample does not resync: if a byte is ever lost the sample alignment
  is off until the board is reset.  Received audio then sounds like loud noise.

Examples
--------
    python scripts/serial_wav.py COM4 song.wav
    python scripts/serial_wav.py COM4 song.wav -b 921600 -r 44100 --tail 1500
    python scripts/serial_wav.py COM4 song.wav -o out.wav
    python scripts/serial_wav.py --no-serial song.wav      # loopback, no board

Requires:  pip install pyserial numpy
"""

from __future__ import annotations

import argparse
import sys
import threading
import time
import wave
from datetime import datetime
from pathlib import Path

import numpy as np
import serial

from serial_send import BITS_PER_BYTE_ON_WIRE, list_ports, normalize_port

DEFAULT_BAUD = 921_600  # matches utils.Env.BaudRate
DEFAULT_RATE = 44_100   # matches utils.Env.sampleRate
DEFAULT_TAIL_MS = 1000.0
BYTES_PER_SAMPLE = 2    # matches utils.Env.sampleWidth = 16
CHUNK = 4096

RECEIVED_DIR = Path(__file__).resolve().parent / "received_file"


# ---------------------------------------------------------------- WAV <-> PCM

def read_wav_mono16(path: Path, rate: int) -> tuple[np.ndarray, int]:
    """Read any PCM wav, return (int16 mono samples at ``rate``, original rate)."""
    with wave.open(str(path), "rb") as w:
        channels = w.getnchannels()
        width = w.getsampwidth()
        src_rate = w.getframerate()
        raw = w.readframes(w.getnframes())

    if width == 1:  # unsigned 8-bit
        data = (np.frombuffer(raw, np.uint8).astype(np.float32) - 128.0) / 128.0
    elif width == 2:
        data = np.frombuffer(raw, "<i2").astype(np.float32) / 32768.0
    elif width == 3:  # packed 24-bit: sign-extend into int32
        b = np.frombuffer(raw, np.uint8).reshape(-1, 3).astype(np.int32)
        ints = b[:, 0] | (b[:, 1] << 8) | (b[:, 2] << 16)
        ints = np.where(ints & 0x800000, ints - (1 << 24), ints)
        data = ints.astype(np.float32) / 8388608.0
    elif width == 4:
        data = np.frombuffer(raw, "<i4").astype(np.float32) / 2147483648.0
    else:
        raise ValueError(f"unsupported sample width: {width} bytes")

    if channels > 1:
        data = data.reshape(-1, channels).mean(axis=1)

    if src_rate != rate and data.size:
        n_out = int(round(data.size * rate / src_rate))
        t_out = np.arange(n_out) * (src_rate / rate)
        data = np.interp(t_out, np.arange(data.size), data).astype(np.float32)

    return np.clip(data * 32768.0, -32768, 32767).astype("<i2"), src_rate


def write_wav_mono16(path: Path, pcm: bytes, rate: int) -> None:
    path.parent.mkdir(parents=True, exist_ok=True)
    with wave.open(str(path), "wb") as w:
        w.setnchannels(1)
        w.setsampwidth(BYTES_PER_SAMPLE)
        w.setframerate(rate)
        w.writeframes(pcm)


# ------------------------------------------------------------------- transfer

class Collector:
    """Gathers bytes from the reader thread until ``expected`` have arrived."""

    def __init__(self, expected: int) -> None:
        self.expected = expected
        self.data = bytearray()
        self.done = threading.Event()
        self.last_rx = time.monotonic()
        self.lock = threading.Lock()

    def feed(self, chunk: bytes) -> None:
        if not chunk:
            return
        with self.lock:
            room = self.expected - len(self.data)
            self.data += chunk[:room]
            self.last_rx = time.monotonic()
            if len(self.data) >= self.expected:
                self.done.set()


def reader_loop(ser, col: Collector, stop: threading.Event) -> None:
    while not stop.is_set() and not col.done.is_set():
        try:
            data = ser.read(ser.in_waiting or 1)
        except serial.SerialException as exc:
            print(f"\nerror: read failed: {exc}", file=sys.stderr)
            stop.set()
            return
        col.feed(data)


def progress(sent: int, total: int, col: Collector) -> str:
    return (
        f"\rTX {sent / 1024:8.1f}/{total / 1024:.1f} KiB ({sent / max(total, 1):4.0%})"
        f"  |  RX {len(col.data) / 1024:8.1f}/{col.expected / 1024:.1f} KiB   "
    )


def output_path(args: argparse.Namespace) -> Path:
    if args.output:
        return Path(args.output)
    stamp = datetime.now().strftime("%Y%m%d_%H%M%S")
    return RECEIVED_DIR / f"{Path(args.file).stem}_fx_{stamp}.wav"


def run(args: argparse.Namespace) -> int:
    src = Path(args.file)
    if not src.is_file():
        print(f"error: no such file: {src}", file=sys.stderr)
        return 1
    try:
        samples, src_rate = read_wav_mono16(src, args.rate)
    except (wave.Error, ValueError) as exc:
        print(f"error: cannot read {src}: {exc}", file=sys.stderr)
        return 1

    tail = np.zeros(int(args.tail / 1000.0 * args.rate), dtype="<i2")
    wire = np.concatenate([samples, tail]).tobytes()

    ser = None
    if not args.no_serial:
        port = normalize_port(args.port)
        try:
            ser = serial.Serial(port, args.baud, timeout=0.1)
        except serial.SerialException as exc:
            print(f"error: could not open {port}: {exc}", file=sys.stderr)
            print("       run with --list-ports to see what is available.", file=sys.stderr)
            return 1
        ser.reset_input_buffer()
        target = f"{port} @ {args.baud} baud"
    else:
        target = "(--no-serial loopback)"

    secs = len(wire) * BITS_PER_BYTE_ON_WIRE / args.baud
    note = f", resampled from {src_rate} Hz" if src_rate != args.rate else ""
    print(
        f"Sending {src.name}: {samples.size} samples + {tail.size} tail "
        f"@ {args.rate} Hz mono 16-bit{note}\n"
        f"  {len(wire)} B -> {target}, ~{secs:.1f} s.  Ctrl-C to stop.\n"
    )

    col = Collector(len(wire))
    stop = threading.Event()
    reader = None
    if ser is not None:
        reader = threading.Thread(target=reader_loop, args=(ser, col, stop),
                                  name="uart-reader", daemon=True)

    started = time.monotonic()
    interrupted = False
    try:
        if reader is not None:
            reader.start()
        sent = 0
        for i in range(0, len(wire), CHUNK):
            if stop.is_set():
                break
            chunk = wire[i : i + CHUNK]
            if ser is not None:
                ser.write(chunk)  # blocking; the port paces the loop
            else:
                col.feed(chunk)   # loopback: pretend the FPGA passed it through
            sent += len(chunk)
            sys.stdout.write(progress(sent, len(wire), col))
            sys.stdout.flush()
        if ser is not None:
            ser.flush()

        col.last_rx = max(col.last_rx, time.monotonic())
        while not col.done.is_set() and not stop.is_set():
            time.sleep(0.1)
            sys.stdout.write(progress(sent, len(wire), col))
            sys.stdout.flush()
            if time.monotonic() - col.last_rx > args.timeout:
                print(f"\n\nwarning: nothing received for {args.timeout:.1f} s; "
                      f"saving what arrived.", file=sys.stderr)
                break
    except KeyboardInterrupt:
        interrupted = True
    except serial.SerialException as exc:
        print(f"\nerror: write failed: {exc}", file=sys.stderr)
    finally:
        stop.set()
        if reader is not None and reader.is_alive():
            reader.join(timeout=1.0)
        if ser is not None:
            ser.close()

    print(f"\n\nDone in {time.monotonic() - started:.1f} s.")
    with col.lock:
        pcm = bytes(col.data)
    pcm = pcm[: len(pcm) - len(pcm) % BYTES_PER_SAMPLE]
    if not pcm:
        print("Nothing received; nothing saved.", file=sys.stderr)
        return 1

    complete = len(pcm) == len(wire)
    path = output_path(args)
    if not complete:
        path = path.with_name(path.stem + "_partial" + path.suffix)
    write_wav_mono16(path, pcm, args.rate)
    print(f"{'Saved' if complete else 'Saved INCOMPLETE file'} "
          f"({len(pcm) // BYTES_PER_SAMPLE} samples, "
          f"{len(pcm) / BYTES_PER_SAMPLE / args.rate:.2f} s): {path}")
    return 0 if complete and not interrupted else 1


def parse_args(argv=None) -> argparse.Namespace:
    parser = argparse.ArgumentParser(
        description="Send a .wav through the FPGA effects and save the processed .wav.",
        formatter_class=argparse.ArgumentDefaultsHelpFormatter,
    )
    parser.add_argument("port", nargs="?",
                        help='serial port: "COM4", "COM/4", "4", or "/dev/ttyUSB0"')
    parser.add_argument("file", nargs="?", help=".wav file to process")
    parser.add_argument("-b", "--baud", type=int, default=DEFAULT_BAUD, help="baud rate")
    parser.add_argument("-r", "--rate", type=int, default=DEFAULT_RATE,
                        help="FPGA sample rate in Hz (input is resampled to this)")
    parser.add_argument("--tail", type=float, default=DEFAULT_TAIL_MS,
                        help="ms of silence appended to flush delay/reverb out of the FPGA")
    parser.add_argument("-o", "--output",
                        help="output .wav (default: scripts/received_file/<name>_fx_<time>.wav)")
    parser.add_argument("-t", "--timeout", type=float, default=3.0,
                        help="seconds of silence before giving up")
    parser.add_argument("--no-serial", action="store_true",
                        help="no port: loop samples straight back (test without a board)")
    parser.add_argument("--list-ports", action="store_true", help="list serial ports and exit")
    args = parser.parse_args(argv)

    if args.no_serial and args.port and not args.file:
        args.file, args.port = args.port, None
    return args


def main(argv=None) -> int:
    args = parse_args(argv)
    if args.list_ports:
        list_ports()
        return 0
    if not args.port and not args.no_serial:
        print("error: no port given. Try --list-ports. For help -h", file=sys.stderr)
        return 2
    if not args.file:
        print("error: no .wav file given.", file=sys.stderr)
        return 2
    return run(args)


if __name__ == "__main__":
    sys.exit(main())
