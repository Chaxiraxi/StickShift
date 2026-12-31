#!/usr/bin/env bash
# Run from the repository root with Kotlin 2, Java and FFmpeg with libvpx.
set -euo pipefail
tmp=$(mktemp -d)
trap 'rm -rf "$tmp"' EXIT
src=app/src/main/java/com/sumitrawat/stickshift
kotlinc "$src"/{ChromaPlane,WebmAlpha,AnimatedWebP}.kt tests/*.kt -include-runtime -d "$tmp/test.jar"
java -cp "$tmp/test.jar" com.sumitrawat.stickshift.ChromaPlaneTestKt
cd "$tmp"
ffmpeg -loglevel error -f lavfi -i "nullsrc=s=128x96:r=10:d=1,format=yuva420p,geq=lum=100:cb=128:cr=128:a='if(lt(X,10+N*8),0,if(lt(X,90),127,255))'" -c:v libvpx-vp9 -lossless 1 -auto-alt-ref 0 test.webm
ffmpeg -loglevel error -f lavfi -i color=black:s=128x96:r=10:d=1 -c:v libvpx-vp9 opaque.webm
java -cp test.jar com.sumitrawat.stickshift.WebmAlphaTestKt test.webm opaque.webm mask.ivf
ffmpeg -loglevel error -c:v libvpx-vp9 -i test.webm -vf alphaextract -f rawvideo ref.raw
ffmpeg -loglevel error -i mask.ivf -vf extractplanes=y -f rawvideo mask.raw
cmp ref.raw mask.raw
echo "VP9 alpha matches libvpx"
