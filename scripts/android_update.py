#!/usr/bin/env python3
"""Prepare a verified APK's Android update entry and merge it for publication."""

import argparse
import hashlib
import json
from pathlib import Path
import re
import subprocess


CHANNELS = ("stable", "prerelease", "snapshot")
RELEASE_DOWNLOADS = "https://github.com/opents-project/opents-android/releases/download"
FEED_URL = f"{RELEASE_DOWNLOADS}/update-feed/updates.json"
PACKAGE = "org.opents.android"
MAX_VERSION_CODE = 2_100_000_000
MAX_APK_SIZE = 256 * 1024 * 1024


def apk_name(code):
    return f"OpenTS-Android-{code}.apk"


def apk_url(code, release_tag=None):
    tag = release_tag or f"android-{code}"
    return f"{RELEASE_DOWNLOADS}/{tag}/{apk_name(code)}"


def version_tag(name):
    if re.fullmatch(r"(?:0|[1-9][0-9]*)\.(?:0|[1-9][0-9]*)\.(?:0|[1-9][0-9]*)", name):
        return f"v{name}"
    return None


def validate_version(code, name):
    if type(code) is not int or not 1 <= code <= MAX_VERSION_CODE:
        raise ValueError("versionCode must be an integer between 1 and 2100000000")
    if not isinstance(name, str) or not re.fullmatch(r"[0-9A-Za-z][0-9A-Za-z.+-]*", name):
        raise ValueError("versionName must start with a letter or digit and contain only letters, digits, . + -")


def parse_version_code(code):
    if not re.fullmatch(r"[1-9][0-9]{0,9}", code):
        raise argparse.ArgumentTypeError("Expected a decimal versionCode without a sign or leading zeros")
    return int(code)


def prepare_entry(channel, code, name, apk, aapt2, release_tag=None):
    if release_tag and release_tag != version_tag(name):
        raise ValueError("The release tag must be vMAJOR.MINOR.PATCH and match versionName")
    if apk.name != apk_name(code) or not 0 < apk.stat().st_size <= MAX_APK_SIZE:
        raise ValueError(f"Expected {apk_name(code)} within the app's download size limit")
    badging = subprocess.check_output([aapt2, "dump", "badging", str(apk)], text=True)
    package = re.search(r"^package: name='([^']*)' versionCode='([^']*)' versionName='([^']*)'", badging, re.M)
    if package is None or package.groups() != (PACKAGE, str(code), name):
        raise ValueError("The signed APK does not match the expected package, versionCode and versionName")
    checksum = hashlib.sha256()
    with apk.open("rb") as source:
        for block in iter(lambda: source.read(64 * 1024), b""):
            checksum.update(block)
    return {channel: {"versionCode": code, "versionName": name, "apk": apk_url(code, release_tag), "sha256": checksum.hexdigest()}}


def validate_feed(feed):
    if not isinstance(feed, dict) or feed.keys() - set(CHANNELS):
        raise ValueError("Expected a feed containing only Android update channels")
    codes = set()
    for channel, entry in feed.items():
        if not isinstance(entry, dict) or entry.keys() != {"versionCode", "versionName", "apk", "sha256"}:
            raise ValueError(f"Invalid update entry for {channel}")
        code = entry["versionCode"]
        validate_version(code, entry["versionName"])
        if code in codes:
            raise ValueError("Each published APK must have a distinct versionCode across channels")
        codes.add(code)
        urls = {apk_url(code), apk_url(code, version_tag(entry["versionName"]))}
        if entry["apk"] not in urls:
            raise ValueError(f"Invalid production APK URL for {channel}")
        if not isinstance(entry["sha256"], str) or not re.fullmatch(r"[0-9a-f]{64}", entry["sha256"]):
            raise ValueError(f"Invalid APK SHA-256 for {channel}")


def merge_entry(current, candidate):
    validate_feed(current)
    validate_feed(candidate)
    if len(candidate) != 1:
        raise ValueError("An update candidate must contain exactly one channel")
    channel, entry = next(iter(candidate.items()))
    if current.get(channel) == entry:
        return current
    newest = max((item["versionCode"] for item in current.values()), default=0)
    if entry["versionCode"] <= newest:
        raise ValueError(f"versionCode must exceed every published channel (highest: {newest})")
    return current | candidate


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    commands = parser.add_subparsers(dest="command", required=True)
    for command in ("check", "candidate"):
        subparser = commands.add_parser(command)
        subparser.add_argument("channel", choices=CHANNELS)
        subparser.add_argument("version_code", type=parse_version_code)
        subparser.add_argument("version_name")
        if command == "candidate":
            subparser.add_argument("apk", type=Path)
            subparser.add_argument("--aapt2", required=True)
            subparser.add_argument("--release-tag")
    merge = commands.add_parser("merge")
    merge.add_argument("candidate", type=Path)
    existing = merge.add_mutually_exclusive_group(required=True)
    existing.add_argument("--current", type=Path)
    existing.add_argument("--first-release", action="store_true")
    args = parser.parse_args()
    try:
        if args.command == "merge":
            current = json.loads(args.current.read_text()) if args.current else {}
            result = merge_entry(current, json.loads(args.candidate.read_text()))
        else:
            validate_version(args.version_code, args.version_name)
            if args.command == "check":
                print(FEED_URL)
                return
            result = prepare_entry(args.channel, args.version_code, args.version_name, args.apk,
                                   args.aapt2, args.release_tag)
        print(json.dumps(result, indent=2))
    except (OSError, ValueError, subprocess.CalledProcessError) as error:
        parser.error(str(error))


if __name__ == "__main__":
    main()
