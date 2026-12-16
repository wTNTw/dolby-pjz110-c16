#!/usr/bin/env bash
# Build only the renderer against the exact integrated decoder ABI.
set -euo pipefail
B=$1
tmp=$2
lib=$3
src=$(dirname "$0")
"$B/clang" --target=aarch64-linux-android30 -Oz -fPIC -ffreestanding -fno-builtin -fno-stack-protector \
    -fno-jump-tables -mbranch-protection=none -mno-outline-atomics -fno-asynchronous-unwind-tables -fno-unwind-tables \
    -ffunction-sections -Wall -Wextra -Werror -mgeneral-regs-only -c "$src/hook_ac4.c" -o "$tmp/ac4.o"
"$B/ld.lld" -T "$src/hook_ac4.ld" -nostdlib -static --no-dynamic-linker "$tmp/ac4.o" -o "$tmp/ac4.elf"
"$B/llvm-readelf" -r "$tmp/ac4.elf" > "$tmp/ac4.reloc"
if grep -q R_AARCH64 "$tmp/ac4.reloc"; then exit 1; fi
"$B/llvm-objcopy" -O binary --only-section=.text "$tmp/ac4.elf" "$tmp/ac4.bin"
python3 - "$lib" "$tmp/ac4.bin" <<'PY'
from pathlib import Path
from hashlib import sha256
import sys
lib, code = map(Path, sys.argv[1:])
data, render = lib.read_bytes(), code.read_bytes()
if sha256(data).hexdigest() != '2b22e8c322b8c7994571e97ab1b842e4e8555d47ab79bc6b77742ebd6ddee072':
    raise SystemExit('Unexpected Dolby AC-4 decoder build')
if sha256(render).hexdigest() != 'c94e7e4b3e44f25d3b9bef35c6f624a0c0ebbf60d87d00451761882c92837640':
    raise SystemExit('AC-4 renderer differs from the tested build. Use NDK 27.2.12479018.')
start = 0x2e25c0
size = 6712
if len(render)>size or sha256(data[start:start+size]).hexdigest()!='b4596d154b99027c561294fb2b24041cce22e704b3534abfe64f2cba67a92b38':
    raise SystemExit('Unexpected AC-4 renderer size or layout')
lib.write_bytes(data[:start] + render.ljust(size,b'\0') + data[start+size:])
print('AC-4 7.1.4 renderer',len(render),'bytes, decoder SHA256',sha256(lib.read_bytes()).hexdigest())
PY
