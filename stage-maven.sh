#!/usr/bin/env bash
# Stage a new fixed version in a checkout of the maven branch.
set -euo pipefail
repo=${1:?Usage: stage-maven.sh REPO}
version=$(cat VERSION)
[[ $version =~ ^[0-9]+\.[0-9]+\.[0-9]+$ ]] || exit 2
[[ ${2:-} == --base-only ]] || command -v gradle >/dev/null || { echo "Gradle 8.9 required" >&2; exit 1; }
for artifact in rtp-core rtp-android rtp-ffmpeg rtp-miracast; do
  [[ ! -e "$repo/io/github/zhanghowie/$artifact/$version" ]] || { echo "$artifact $version already exists" >&2; exit 1; }
done
for artifact in rtp-core rtp-android rtp-ffmpeg; do
dependency=""
if [[ $artifact != rtp-core ]]; then
  dependency="<dependencies><dependency><groupId>io.github.zhanghowie</groupId><artifactId>rtp-core</artifactId><version>$version</version><type>aar</type></dependency></dependencies>"
fi
base="$repo/io/github/zhanghowie/$artifact"
mkdir -p "$base"
mkdir "$base/$version"
file="$base/$version/$artifact-$version"
cp "build/$artifact.aar" "$file.aar"
cat > "$file.pom" <<POM
<project xmlns="http://maven.apache.org/POM/4.0.0">
  <modelVersion>4.0.0</modelVersion>
  <groupId>io.github.zhanghowie</groupId>
  <artifactId>$artifact</artifactId>
  <version>$version</version>
  <packaging>aar</packaging>
  <name>AndroidRtpCodec</name>
  <description>RTP video packetization, jitter buffering and Android Surface decoding</description>
  <url>https://github.com/ZhangHowie/AndroidRtpCodec</url>
  $dependency
</project>
POM
python3 - "$base" "$version" <<'PY'
import datetime, hashlib, pathlib, sys, zipfile
base, version = pathlib.Path(sys.argv[1]), sys.argv[2]
with zipfile.ZipFile(base/version/f'{base.name}-{version}-sources.jar','w',zipfile.ZIP_DEFLATED) as jar:
    for root in (base.name,):
        for path in pathlib.Path(root).glob('rtp/*.java'):
            jar.write(path,path.relative_to(root))
versions = sorted((d.name for d in base.iterdir() if d.is_dir()),
                  key=lambda v: tuple(map(int,v.split('.'))))
timestamp = datetime.datetime.now(datetime.timezone.utc).strftime('%Y%m%d%H%M%S')
metadata = base/'maven-metadata.xml'
metadata.write_text(f"""<metadata>
  <groupId>io.github.zhanghowie</groupId>
  <artifactId>{base.name}</artifactId>
  <versioning>
    <latest>{versions[-1]}</latest>
    <release>{versions[-1]}</release>
    <versions>{''.join('<version>'+v+'</version>' for v in versions)}</versions>
    <lastUpdated>{timestamp}</lastUpdated>
  </versioning>
</metadata>
""")
for file in [metadata,*list((base/version).iterdir())]:
    for alg in ('sha1','sha256'):
        pathlib.Path(str(file)+'.'+alg).write_text(hashlib.new(alg,file.read_bytes()).hexdigest())
PY
done
# CI 可先准备基础模块，再从暂存仓库构建 Miracast。
if [[ ${2:-} != --base-only ]]; then
# 让 Android Gradle Plugin 从 release 变体生成 AAR、源码、POM 和 Gradle 元数据。
repo=$(cd "$repo" && pwd)
gradle -p rtp-miracast -PcoreRepo="$repo" -PpublishRepo="$repo" publishReleasePublicationToStagingRepository
fi
mkdir -p "$repo/sources"
cp build/native/arm64-v8a/ffmpeg.tar.xz "$repo/sources/ffmpeg-7.1.3.tar.xz"
cp rtp-ffmpeg/{COPYING.LGPLv2.1,NOTICE,build-native.sh,decoder.c} "$repo/sources/"
