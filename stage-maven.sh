#!/usr/bin/env bash
# Stage a new fixed version in a checkout of the maven branch.
set -euo pipefail
repo=${1:?Usage: stage-maven.sh REPO VERSION}
version=${2:?Missing version}
[[ $version =~ ^[0-9]+\.[0-9]+\.[0-9]+$ ]] || exit 2
artifact=android-rtp-codec
base="$repo/io/github/zhanghowie/$artifact"
mkdir -p "$base"
mkdir "$base/$version"
file="$base/$version/$artifact-$version"
cp build/android-rtp-codec.aar "$file.aar"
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
</project>
POM
python3 - "$base" "$version" <<'PY'
import datetime, hashlib, pathlib, sys, zipfile
base, version = pathlib.Path(sys.argv[1]), sys.argv[2]
with zipfile.ZipFile(base/version/f'{base.name}-{version}-sources.jar','w',zipfile.ZIP_DEFLATED) as jar:
    for root in ('src','android'):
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
