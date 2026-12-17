"""Generate unencrypted, single-program TS test vectors. No capture from a physical sender."""
import math
import pathlib
import struct
import subprocess

assets = pathlib.Path("android-test/src/main/assets")
video = ["ffmpeg", "-loglevel", "error", "-y", "-f", "lavfi", "-i",
         "testsrc2=size=320x240:rate=25"]
opts = ["-t", "2", "-c:v", "libx264", "-g", "25", "-bf", "0", "-preset", "veryfast",
        "-b:v", "360k", "-muxdelay", "0", "-f", "mpegts"]
subprocess.run(video + ["-f", "lavfi", "-i", "sine=frequency=440:sample_rate=48000",
                        "-ac", "2", "-c:a", "aac"] + opts + [assets/"av-aac.ts"],check=True)
raw = subprocess.check_output(video + opts + ["pipe:1"])

def crc32(data):
    # MPEG-2 PSI CRC: high bit first, no reflected input or final XOR.
    crc = 0xffffffff
    for b in data:
        crc ^= b << 24
        for _ in range(8):
            crc = ((crc << 1) ^ (0x04c11db7 if crc >> 31 else 0)) & 0xffffffff
    return struct.pack(">I", crc)

def add_pcm(p):
    # FFmpeg's single-program PMT sits in one packet with pointer_field zero.
    assert p[4:6] == b'\0\x02'
    section = bytearray(p[5:8+(p[7] | (p[6]&15)<<8)-4])
    section[2] += 5
    section.extend(bytes.fromhex("83 e1 01 f0 00"))
    return (p[:5]+section+crc32(section)).ljust(188,b'\xff')

cc = 0
def pcm(index):
    global cc
    # Each PES carries six 80-frame WFD AUs, i.e. 10 ms at 48 kHz.
    t = 900*index
    pts = bytes([0x21, (t>>22)&255, ((t>>14)&254)|1, (t>>7)&255, ((t<<1)&254)|1])
    audio = bytes.fromhex("a0 06 00 11") + b''.join(
        struct.pack(">h", int(4000*math.sin(2*math.pi*440*n/48000)))*2
        for n in range(index*480,index*480+480))
    pes = b'\0\0\1\xbd'+struct.pack(">H",len(audio)+8)+b'\x80\x80\x05'+pts+audio
    for i in range(0,len(pes),184):
        chunk = pes[i:i+184]
        pad = 184-len(chunk)
        header = bytes([0x47, 0x41 if not i else 1, 1, (0x30 if pad else 0x10)|cc])
        cc = (cc+1)&15
        yield header + (bytes([pad-1,0])+b'\xff'*(pad-2) if pad else b'') + chunk

frame = 0
with (assets/"av-lpcm.ts").open("wb") as out:
    for offset in range(0,len(raw),188):
        p = raw[offset:offset+188]
        pid = ((p[1]&31)<<8)|p[2]
        out.write(add_pcm(p) if pid==4096 else p)
        if pid==256 and p[1]&64:
            for j in range(4):
                out.writelines(pcm(frame*4+j))
            frame+=1
assert frame==50
