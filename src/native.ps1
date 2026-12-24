$z=".\tool\ziglang\zig.exe"
& $z -cc1 -triple aarch64-linux-android30 -emit-obj -pic-level 2 -O3 -ffreestanding -target-feature +neon matrix.c -o a64.o
& $z ld.lld -shared -z max-page-size=16384 -soname liborbit.so --no-undefined a64.o -o lib/arm64-v8a/liborbit.so
& $z -cc1 -triple armv7a-linux-androideabi30 -emit-obj -pic-level 2 -O3 -ffreestanding -target-feature +neon -target-feature +vfp3 matrix.c -o a32.o
& $z ld.lld -shared -soname liborbit.so --no-undefined a32.o -o lib/armeabi-v7a/liborbit.so
