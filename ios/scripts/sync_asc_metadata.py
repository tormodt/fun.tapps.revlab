#!/usr/bin/env python3
"""
Direct App Store Connect API v1 metadata & screenshot sync for iOS and tvOS.
Replaces Ruby/Fastlane deliver (immune to Ruby 4.0 / OpenSSL 3 EC key issues).
Uses Codemagic's built-in APP_STORE_CONNECT_* environment variables.
"""
import base64
import glob
import hashlib
import os
import sys
import time
import jwt
import requests

BASE_URL = "https://api.appstoreconnect.apple.com/v1"


def build_token() -> str:
    key_id = os.environ["APP_STORE_CONNECT_KEY_IDENTIFIER"].strip()
    issuer_id = os.environ["APP_STORE_CONNECT_ISSUER_ID"].strip()
    raw_key = os.environ["APP_STORE_CONNECT_PRIVATE_KEY"].strip()
    if "-----BEGIN" in raw_key:
        pem = raw_key.replace("\\n", "\n")
    else:
        pem = base64.b64decode(raw_key).decode("utf-8")
    now = int(time.time())
    payload = {
        "iss": issuer_id,
        "iat": now,
        "exp": now + 1100,
        "aud": "appstoreconnect-v1",
    }
    return jwt.encode(payload, pem, algorithm="ES256", headers={"kid": key_id, "typ": "JWT"})


def req(method: str, path: str, headers: dict, **kwargs):
    url = path if path.startswith("http") else f"{BASE_URL}{path}"
    resp = requests.request(method, url, headers=headers, timeout=30, **kwargs)
    if resp.status_code >= 400:
        print(f"ASC {method} {path} -> {resp.status_code}: {resp.text[:400]}")
    return resp


def read_txt(path: str) -> str:
    if not os.path.exists(path):
        return ""
    with open(path, "r", encoding="utf-8") as f:
        return f.read().strip()


def sync_screenshots(loc_id: str, ss_dir: str, platform: str, headers: dict):
    if not os.path.isdir(ss_dir):
        print(f"No screenshots directory: {ss_dir}")
        return

    if platform == "TV_OS":
        groups = {"APP_APPLE_TV": sorted(glob.glob(os.path.join(ss_dir, "*APP_APPLE_TV*.png")))}
    else:
        groups = {
            "APP_IPHONE_67": sorted(glob.glob(os.path.join(ss_dir, "*APP_IPHONE_67*.png"))),
            "APP_IPAD_PRO_3GEN_129": sorted(glob.glob(os.path.join(ss_dir, "*APP_IPAD_PRO_3GEN_129*.png"))),
        }

    # Fetch existing screenshot sets
    r = req("GET", f"/appStoreVersionLocalizations/{loc_id}/appScreenshotSets", headers)
    existing_sets = {}
    if r.ok:
        for item in r.json().get("data", []):
            existing_sets[item["attributes"]["screenshotDisplayType"]] = item["id"]

    for display_type, files in groups.items():
        if not files:
            continue
        set_id = existing_sets.get(display_type)
        if not set_id:
            cr = req("POST", "/appScreenshotSets", headers, json={
                "data": {
                    "type": "appScreenshotSets",
                    "attributes": {"screenshotDisplayType": display_type},
                    "relationships": {
                        "appStoreVersionLocalization": {
                            "data": {"type": "appStoreVersionLocalizations", "id": loc_id}
                        }
                    },
                }
            })
            if not cr.ok:
                continue
            set_id = cr.json()["data"]["id"]

        # Check existing screenshots in this set
        er = req("GET", f"/appScreenshotSets/{set_id}/appScreenshots", headers)
        existing_names = set()
        if er.ok:
            for item in er.json().get("data", []):
                state = item["attributes"].get("assetDeliveryState", {}).get("state", "")
                if state in ("COMPLETE", "AWAITING_UPLOAD", "UPLOAD_COMPLETE"):
                    existing_names.add(item["attributes"].get("fileName", ""))

        for fpath in files:
            fname = os.path.basename(fpath)
            if fname in existing_names:
                print(f"  Screenshot already uploaded: {display_type}/{fname}")
                continue
            data = open(fpath, "rb").read()
            md5 = hashlib.md5(data).hexdigest()

            # 1. Reserve screenshot
            res = req("POST", "/appScreenshots", headers, json={
                "data": {
                    "type": "appScreenshots",
                    "attributes": {"fileSize": len(data), "fileName": fname},
                    "relationships": {
                        "appScreenshotSet": {"data": {"type": "appScreenshotSets", "id": set_id}}
                    },
                }
            })
            if not res.ok:
                continue
            ss_obj = res.json()["data"]
            ss_id = ss_obj["id"]
            ops = ss_obj["attributes"].get("uploadOperations", [])

            # 2. Upload binary parts
            ok_upload = True
            for op in ops:
                op_headers = {h["name"]: h["value"] for h in op.get("requestHeaders", [])}
                chunk = data[op["offset"]: op["offset"] + op["length"]]
                ur = requests.request(op["method"], op["url"], headers=op_headers, data=chunk, timeout=60)
                if ur.status_code >= 400:
                    print(f"  Upload chunk failed for {fname}: {ur.status_code}")
                    ok_upload = False
                    break
            if not ok_upload:
                continue

            # 3. Commit upload
            cm = req("PATCH", f"/appScreenshots/{ss_id}", headers, json={
                "data": {
                    "type": "appScreenshots",
                    "id": ss_id,
                    "attributes": {"uploaded": True, "sourceFileChecksum": md5},
                }
            })
            if cm.ok:
                print(f"  Uploaded screenshot: {display_type}/{fname}")


def main():
    if len(sys.argv) < 3:
        print("Usage: sync_asc_metadata.py <bundle_id> <IOS|TV_OS>")
        sys.exit(1)

    bundle_id = sys.argv[1].strip()
    platform = sys.argv[2].strip().upper()
    meta_root = os.path.join("fastlane", "metadata")
    ss_root = os.path.join("fastlane", "screenshots_tvos" if platform == "TV_OS" else "screenshots")

    token = build_token()
    headers = {"Authorization": f"Bearer {token}", "Content-Type": "application/json"}

    # 1. Find App
    r = req("GET", f"/apps?filter[bundleId]={bundle_id}", headers)
    r.raise_for_status()
    apps = r.json().get("data", [])
    if not apps:
        print(f"App not found in App Store Connect for bundleId={bundle_id}")
        sys.exit(1)
    app_id = apps[0]["id"]
    print(f"Syncing {platform} metadata for {bundle_id} (App ID: {app_id})")

    # 2. Sync App Info Localizations (subtitle, privacyPolicyUrl) + Category
    ir = req("GET", f"/apps/{app_id}/appInfos", headers)
    if ir.ok and ir.json().get("data"):
        app_info_id = ir.json()["data"][0]["id"]
        # Set primary category ENTERTAINMENT
        req("PATCH", f"/appInfos/{app_info_id}", headers, json={
            "data": {
                "type": "appInfos",
                "id": app_info_id,
                "relationships": {
                    "primaryCategory": {"data": {"type": "appCategories", "id": "ENTERTAINMENT"}},
                },
            }
        })
        # Fetch existing appInfoLocalizations
        lr = req("GET", f"/appInfos/{app_info_id}/appInfoLocalizations", headers)
        existing_info_locs = {}
        if lr.ok:
            for item in lr.json().get("data", []):
                existing_info_locs[item["attributes"]["locale"]] = item["id"]

        all_locs = sorted(d for d in os.listdir(meta_root) if os.path.isdir(os.path.join(meta_root, d)))
        for loc in all_locs:
            ldir = os.path.join(meta_root, loc)
            if not os.path.isdir(ldir):
                continue
            attrs = {}
            sub = read_txt(os.path.join(ldir, "subtitle.txt"))
            priv = read_txt(os.path.join(ldir, "privacy_url.txt"))
            if sub:
                attrs["subtitle"] = sub[:30]
            if priv:
                attrs["privacyPolicyUrl"] = priv
            if not attrs:
                continue
            if loc in existing_info_locs:
                req("PATCH", f"/appInfoLocalizations/{existing_info_locs[loc]}", headers, json={
                    "data": {"type": "appInfoLocalizations", "id": existing_info_locs[loc], "attributes": attrs}
                })
            else:
                name = read_txt(os.path.join(ldir, "name.txt"))
                if name:
                    attrs["name"] = name[:30]
                attrs["locale"] = loc
                req("POST", "/appInfoLocalizations", headers, json={
                    "data": {
                        "type": "appInfoLocalizations",
                        "attributes": attrs,
                        "relationships": {"appInfo": {"data": {"type": "appInfos", "id": app_info_id}}},
                    }
                })

    # 3. Find editable App Store Version for platform (IOS or TV_OS)
    vr = req("GET", f"/apps/{app_id}/appStoreVersions?filter[platform]={platform}", headers)
    if not vr.ok or not vr.json().get("data"):
        print(f"No editable {platform} appStoreVersion found.")
        return
    editable = None
    for v in vr.json()["data"]:
        st = v["attributes"].get("appStoreState", "")
        if st in ("PREPARE_FOR_SUBMISSION", "DEVELOPER_REJECTED", "REJECTED", "WAITING_FOR_REVIEW"):
            editable = v
            break
    if not editable:
        editable = vr.json()["data"][0]
    ver_id = editable["id"]

    # Update copyright on version
    copyright_txt = read_txt(os.path.join(meta_root, "copyright.txt")) or "2027 Tapps"
    req("PATCH", f"/appStoreVersions/{ver_id}", headers, json={
        "data": {"type": "appStoreVersions", "id": ver_id, "attributes": {"copyright": copyright_txt}}
    })

    # 4. Sync Version Localizations (description, keywords, promotionalText, URLs) + Screenshots
    vlr = req("GET", f"/appStoreVersions/{ver_id}/appStoreVersionLocalizations", headers)
    existing_ver_locs = {}
    if vlr.ok:
        for item in vlr.json().get("data", []):
            existing_ver_locs[item["attributes"]["locale"]] = item["id"]

    all_locs = sorted(d for d in os.listdir(meta_root) if os.path.isdir(os.path.join(meta_root, d)))
    for loc in all_locs:
        ldir = os.path.join(meta_root, loc)
        if not os.path.isdir(ldir):
            continue
        attrs = {}
        desc = read_txt(os.path.join(ldir, "description.txt"))
        kw = read_txt(os.path.join(ldir, "keywords.txt"))
        promo = read_txt(os.path.join(ldir, "promotional_text.txt"))
        supp = read_txt(os.path.join(ldir, "support_url.txt"))
        mkt = read_txt(os.path.join(ldir, "marketing_url.txt"))
        if desc:
            attrs["description"] = desc[:4000]
        if kw:
            attrs["keywords"] = kw[:100]
        if promo:
            attrs["promotionalText"] = promo[:170]
        if supp:
            attrs["supportUrl"] = supp
        if mkt:
            attrs["marketingUrl"] = mkt

        loc_id = existing_ver_locs.get(loc)
        if loc_id:
            pr = req("PATCH", f"/appStoreVersionLocalizations/{loc_id}", headers, json={
                "data": {"type": "appStoreVersionLocalizations", "id": loc_id, "attributes": attrs}
            })
            if pr.ok:
                print(f"  Updated {platform} {loc} version localization")
        else:
            attrs["locale"] = loc
            cr = req("POST", "/appStoreVersionLocalizations", headers, json={
                "data": {
                    "type": "appStoreVersionLocalizations",
                    "attributes": attrs,
                    "relationships": {
                        "appStoreVersion": {"data": {"type": "appStoreVersions", "id": ver_id}}
                    },
                }
            })
            if cr.ok:
                loc_id = cr.json()["data"]["id"]
                print(f"  Created {platform} {loc} version localization")

        if loc_id and loc == "en-US":
            sync_screenshots(loc_id, os.path.join(ss_root, "en-US"), platform, headers)

    # 5. Fill TestFlight Beta App Localization (feedbackEmail) so TestFlight info is always populated
    blr = req("GET", f"/apps/{app_id}/betaAppLocalizations", headers)
    if blr.ok and blr.json().get("data"):
        for bitem in blr.json()["data"]:
            req("PATCH", f"/betaAppLocalizations/{bitem['id']}", headers, json={
                "data": {
                    "type": "betaAppLocalizations",
                    "id": bitem["id"],
                    "attributes": {"feedbackEmail": "tapps-support@ttonnesen.no"},
                }
            })

    print(f"DONE syncing {platform} metadata & screenshots for {bundle_id}!")


if __name__ == "__main__":
    main()
