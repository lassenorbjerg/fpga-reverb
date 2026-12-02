
main ?= "top.Top"
venv ?= ./scripts/.venv
port ?= "COM4"
sampleRate ?= "44100"
baud ?= "921600"


all:
	sbt "runMain $(main)"

activate_unix:
	source $(venv)/bin/activate

activate:  # run the echoed command
	echo $(venv)/Scripts/Activate.ps1

# following rules assumes venv has been activated

playback:
	python scripts/serial_send.py $(port) -b $(baud) -r $(sampleRate) --recv play

hex:
	python scripts/serial_send.py $(port) -b $(baud) -r $(sampleRate) --recv hex

# send a .wav through the FPGA effects, result lands in scripts/received_file/
# usage: make wav file=path/to/song.wav [tail=1500]
file ?=
tail ?= 1000
wav:
	python scripts/serial_wav.py $(port) "$(file)" -b $(baud) -r $(sampleRate) --tail $(tail)

test_audio:
	python scripts/serial_recv.py -m tone --freq 1000

devices:
	python scripts/serial_send.py --list-devices

ports:
	python scripts/serial_send.py --list-ports

vars:
	echo "main=$(main) \
	venv=$(venv) \
	port=$(port) \
	sampleRate=$(sampleRate) \
	baud=$(baud)"
