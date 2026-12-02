import argparse
import hashlib
import json
import subprocess
from pathlib import Path


def git(repo, *arguments):
    return subprocess.check_output(["git", "-C", str(repo), *arguments])


def digest(entries):
    value = hashlib.sha256()
    for name, content_hash in entries:
        value.update(name.encode("utf-8") + b"\0" + content_hash.encode("ascii") + b"\n")
    return value.hexdigest()


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("repo", type=Path)
    options = parser.parse_args()
    repo = options.repo.resolve()
    names = git(repo, "ls-files", "-z", "--cached", "--others", "--exclude-standard")
    entries = []
    for name in sorted(set(names.decode("utf-8").split("\0")) - {""}):
        source = repo / name
        content_hash = hashlib.sha256(source.read_bytes()).hexdigest() if source.is_file() else "deleted"
        entries.append((name, content_hash))
    patch = git(repo, "diff", "--binary", "HEAD", "--")
    engine = [(name, value) for name, value in entries if name.startswith("js/") and not name.startswith("js/test/")]
    print(json.dumps({
        "commit": git(repo, "rev-parse", "HEAD").decode().strip(),
        "dirty": bool(git(repo, "status", "--porcelain", "--untracked-files=normal").strip()),
        "sourceSha256": digest(entries),
        "diffSha256": hashlib.sha256(patch).hexdigest(),
        "engineSourceSha256": digest(engine),
        "fileCount": len(entries),
    }))


if __name__ == "__main__":
    main()
