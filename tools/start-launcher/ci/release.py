"""NSIS 릴리스 검증·비공개 S3 발행. GitLab Runner의 기존 AWS 인증을 사용한다."""

import argparse
import base64
from datetime import datetime, timezone
import hashlib
import json
import os
from pathlib import Path
import re
import struct
import subprocess
import tempfile
from urllib.parse import urlsplit
import zipfile

ROOT = Path(__file__).resolve().parents[3]
ICON = ROOT / "deployment/frontend/public/favicon.ico"


def sha256(data):
    return hashlib.sha256(data).hexdigest()


def icon_frames(data):
    reserved, kind, count = struct.unpack_from("<HHH", data)
    if reserved != 0 or kind != 1 or not 1 <= count <= 32:
        raise ValueError("GS 아이콘 형식 오류")
    frames = []
    for index in range(count):
        size, offset = struct.unpack_from("<II", data, 6 + 16 * index + 8)
        if not size or offset + size > len(data):
            raise ValueError("GS 아이콘 프레임 오류")
        frames.append(data[offset : offset + size])
    return frames


def verify(directory, bundle, production=False, icon=ICON):
    with zipfile.ZipFile(bundle) as archive:
        launcher = json.loads(archive.read("launcher.json"))
        plugin = json.loads(archive.read("plugins/gscode/plugin.json"))
    version = launcher["version"]
    if not re.fullmatch(r"\d+\.\d+\.\d+", version):
        raise ValueError("릴리스 버전 형식 오류")
    stem = f"GSCode-Setup-{version}"
    exe, meta = Path(directory) / f"{stem}.exe", Path(directory) / f"{stem}.json"
    if exe.is_symlink() or meta.is_symlink() or not exe.is_file() or not meta.is_file():
        raise ValueError("릴리스 파일 누락·경로 오류")
    if not 64 <= exe.stat().st_size <= 64 * 1024 * 1024 or meta.stat().st_size > 16384:
        raise ValueError("릴리스 파일 크기 오류")
    binary, metadata_bytes = exe.read_bytes(), meta.read_bytes()
    metadata = json.loads(metadata_bytes)
    pe = struct.unpack_from("<I", binary, 0x3C)[0]
    if binary[:2] != b"MZ" or binary[pe : pe + 4] != b"PE\0\0":
        raise ValueError("Windows EXE 형식 오류")
    expected = {"launcherVersion": version, "pluginVersion": plugin["version"], "sha256": sha256(binary), "sourceSha256": sha256(Path(bundle).read_bytes())}
    if any(metadata.get(key) != value for key, value in expected.items()):
        raise ValueError("버전·EXE·원본 ZIP 검증 불일치")
    for key in ("portalUrl", "mcpUrl", "gitlabUrl"):
        url = urlsplit(metadata[key])
        if not url.hostname or url.username or url.password or url.query or url.fragment:
            raise ValueError("공개 연결 주소 형식 오류")
        local = url.hostname in ("localhost", "127.0.0.1", "::1") or url.hostname.endswith(".localhost")
        if (production and (url.scheme != "https" or local)) or (url.scheme != "https" and not (url.scheme == "http" and local)):
            raise ValueError("운영용 주소에 로컬·HTTP 주소를 사용할 수 없음")
    if not all(frame in binary for frame in icon_frames(Path(icon).read_bytes())):
        raise ValueError("GS favicon이 EXE에 포함되지 않음")
    return metadata, {exe.name: (binary, "application/vnd.microsoft.portable-executable"), meta.name: (metadata_bytes, "application/json")}


class AwsCli:
    def call(self, *args):
        result = subprocess.run(["aws", "s3api", *args, "--output", "json", "--no-cli-pager"], capture_output=True, text=True, check=False)
        if result.returncode:
            # CLI 원문에는 환경 주소·요청 정보가 있어 고정 오류만 전달한다.
            raise RuntimeError("S3 작업 실패: 버킷·권한·객체 상태 확인 필요")
        return json.loads(result.stdout or "{}")


def publish(bucket, prefix, commit, metadata, files, client):
    if not re.fullmatch(r"[a-z0-9][a-z0-9.-]{1,61}[a-z0-9]", bucket):
        raise ValueError("S3 버킷 이름 오류")
    if not re.fullmatch(r"launchers/[a-z0-9][a-z0-9/_-]*", prefix) or "//" in prefix or prefix.endswith("/"):
        raise ValueError("S3 설치기 전용 prefix 오류")
    if not re.fullmatch(r"[a-f0-9]{40}", commit):
        raise ValueError("릴리스 원본 commit 오류")
    if not re.fullmatch(r"[a-f0-9]{64}", metadata["sourceSha256"]):
        raise ValueError("릴리스 원본 체크섬 오류")
    base = f"{prefix}/{metadata['launcherVersion']}/{metadata['sourceSha256']}"
    result = {"schemaVersion": 1, "launcherVersion": metadata["launcherVersion"], "pluginVersion": metadata["pluginVersion"], "sourceCommit": commit, "sourceSha256": metadata["sourceSha256"], "sha256": metadata["sha256"], "exeKey": f"{base}/GSCode-Setup-{metadata['launcherVersion']}.exe", "metadataKey": f"{base}/GSCode-Setup-{metadata['launcherVersion']}.json"}
    objects = dict(files)
    # 두 파일이 모두 검증된 뒤 마지막에 발행 완료 표시를 쓴다. latest 포인터는 바꾸지 않는다.
    objects["release.json"] = (None, "application/json")
    with tempfile.TemporaryDirectory(prefix="gscode-publish-") as staging:
        for name, (data, content_type) in objects.items():
            if name == "release.json":
                result["publishedAt"] = datetime.now(timezone.utc).isoformat(timespec="seconds").replace("+00:00", "Z")
                data = (json.dumps(result, ensure_ascii=False, sort_keys=True, indent=2) + "\n").encode()
            body = Path(staging) / name
            body.write_bytes(data)
            checksum = base64.b64encode(hashlib.sha256(data).digest()).decode()
            key = f"{base}/{name}"
            try:
                uploaded = client.call("put-object", "--bucket", bucket, "--key", key, "--body", str(body), "--content-type", content_type, "--cache-control", "no-store", "--metadata", f"sha256={sha256(data)}", "--checksum-algorithm", "SHA256", "--checksum-sha256", checksum, "--if-none-match", "*")
                if uploaded.get("ChecksumSHA256") != checksum:
                    raise RuntimeError("S3 업로드 체크섬 불일치")
            except RuntimeError:
                existing = client.call("head-object", "--bucket", bucket, "--key", key, "--checksum-mode", "ENABLED")
                if name == "release.json":
                    # 재시도는 최초 발행 시각을 유지한다. 다른 릴리스 내용은 여전히 거절한다.
                    if not 0 < existing.get("ContentLength", 0) <= 16384:
                        raise RuntimeError("기존 발행 기록 크기 오류") from None
                    client.call("get-object", "--bucket", bucket, "--key", key, str(body))
                    saved = body.read_bytes()
                    saved_result = json.loads(saved)
                    published_at = saved_result.get("publishedAt", "")
                    if not re.fullmatch(r"\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}Z", published_at):
                        raise RuntimeError("기존 발행 시각 형식 오류") from None
                    datetime.fromisoformat(published_at.replace("Z", "+00:00"))
                    if saved_result != result | {"publishedAt": published_at}:
                        raise RuntimeError("기존 릴리스 객체가 달라 덮어쓰지 않음") from None
                    data = saved
                    checksum = base64.b64encode(hashlib.sha256(data).digest()).decode()
                    result = saved_result
                if existing.get("ChecksumSHA256") != checksum or existing.get("ContentLength") != len(data) or existing.get("Metadata", {}).get("sha256") != sha256(data):
                    raise RuntimeError("기존 릴리스 객체가 달라 덮어쓰지 않음") from None
    return result


def require_publish_ci(environ, commit, head):
    if (environ.get("CI_COMMIT_BRANCH") != "master" or environ.get("CI_COMMIT_REF_PROTECTED") != "true"
            or environ.get("CI_PIPELINE_SOURCE") != "parent_pipeline"
            or not re.fullmatch(r"[a-f0-9]{40}", commit)
            or environ.get("CI_COMMIT_SHA") != commit or head != commit):
        raise ValueError("S3 발행은 보호된 master 자식 CI의 체크아웃과 일치하는 커밋에서만 가능")


def record_build(directory, metadata, environ):
    commit = environ.get("CI_COMMIT_SHA", "")
    if not re.fullmatch(r"[a-f0-9]{40}", commit):
        raise ValueError("GitLab 빌드 커밋 오류")
    origin = {"sourceCommit": commit, "sha256": metadata["sha256"], "sourceSha256": metadata["sourceSha256"]}
    for name in ("CI_PROJECT_ID", "CI_PIPELINE_ID", "CI_JOB_ID"):
        value = environ.get(name, "")
        if not re.fullmatch(r"[1-9][0-9]*", value):
            raise ValueError("GitLab 빌드 식별자 오류")
        origin[name] = value
    (Path(directory) / "build-origin.json").write_text(json.dumps(origin, indent=2) + "\n", encoding="utf-8")


def verify_build_origin(directory, metadata, commit):
    origin = json.loads((Path(directory) / "build-origin.json").read_text(encoding="utf-8"))
    expected = {"sourceCommit": commit, "sha256": metadata["sha256"], "sourceSha256": metadata["sourceSha256"]}
    if any(origin.get(key) != value for key, value in expected.items()):
        raise ValueError("빌드 산출물과 발행 커밋·체크섬 불일치")


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("action", choices=("verify", "publish"))
    parser.add_argument("--directory", required=True, type=Path)
    parser.add_argument("--bundle", required=True, type=Path)
    parser.add_argument("--production", action="store_true")
    parser.add_argument("--record-build", action="store_true")
    parser.add_argument("--bucket", default="")
    parser.add_argument("--prefix", default="launchers/production")
    parser.add_argument("--commit", default="")
    args = parser.parse_args()
    if args.record_build and args.action != "verify":
        raise ValueError("빌드 기록은 GitLab 검증 단계에서만 생성")
    metadata, files = verify(args.directory, args.bundle, args.production or args.action == "publish")
    if args.record_build:
        record_build(args.directory, metadata, os.environ)
    if args.action == "publish":
        head = subprocess.check_output(["git", "rev-parse", "HEAD"], text=True).strip()
        require_publish_ci(os.environ, args.commit, head)
        verify_build_origin(args.directory, metadata, args.commit)
        result = publish(args.bucket, args.prefix, args.commit, metadata, files, AwsCli())
        (args.directory / "release-result.json").write_text(json.dumps(result, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    print(f"{args.action} 완료: GSCode 시작 도우미 {metadata['launcherVersion']}")


if __name__ == "__main__":
    try:
        main()
    except (ValueError, RuntimeError, KeyError, OSError, subprocess.CalledProcessError, zipfile.BadZipFile, struct.error):
        raise SystemExit("설치기 릴리스 실패: 파일·버전·환경 주소·CI 변수·S3 권한을 확인하세요.") from None
