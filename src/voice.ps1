$z=".\tool\ziglang\zig.exe"
& $z -cc1 -triple aarch64-linux-android30 -emit-obj -pic-level 2 -O3 -ffreestanding -target-feature +neon speech.c -o a64.o
& $z ld.lld -shared -z max-page-size=16384 -soname libvoice.so --no-undefined a64.o vosk/jni/arm64-v8a/libvosk.so -o lib/arm64-v8a/libvoice.so
& $z -cc1 -triple armv7a-linux-androideabi30 -emit-obj -pic-level 2 -O3 -ffreestanding -target-feature +neon -target-feature +vfp3 speech.c -o a32.o
& $z ld.lld -shared -soname libvoice.so --no-undefined a32.o vosk/jni/armeabi-v7a/libvosk.so -o lib/armeabi-v7a/libvoice.so

