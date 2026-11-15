# RepBuzz Google Play listing automation

Requires Python 3.9+, ImageMagick 7 (`magick`), and the existing authenticated
Google Cloud CLI session with permission to impersonate the RepBuzz automation
service account. No private key is used. IAM Credentials issues scoped, one-hour
tokens held only in memory. Do not enable HTTP/debug credential logging.

## Local preparation

```sh
python3 scripts/play_store.py prepare --ios-root ../GymTimerPro \
  --output build/play-store/approved-v1
python3 scripts/play_store.py check --output build/play-store/approved-v1
PYTHONDONTWRITEBYTECODE=1 python3 -m unittest discover -s scripts -p 'test_play_store*.py'
```

Preparation verifies the existing validated batch, reads the five Spanish
originals once, adapts iOS metadata, proportionally fits each image in an opaque
1080 × 1920 sRGB canvas, and writes an ordered, hashed manifest. No captures,
cropping, stretching, source writes or authentication occur. Existing output
directories are refused. `--metadata PATH` optionally supplies the complete
15-locale Play text map. It must contain only title, shortDescription and
fullDescription per locale. Defaults reuse localized iOS subtitles and remove
only the exact Apple EULA footer; the existing privacy URL remains unchanged.
Preparation options (`--metadata`, `--ios-root`) are rejected by remote commands.
To revise texts, prepare a new output batch; never change a staged batch in place.

## Remote transaction

Before preflight, coordinate exclusive write access. **The API cannot list open edits. Creating
an edit invalidates any previous edit owned by the same service account.**
Do not assert exclusivity merely because the API authenticated successfully.
An operator must confirm there is no existing edit that needs preservation.
Pending Console clearance is separate: staging can proceed in the isolated edit
while the operator checks Publishing overview. This is not clearance to commit.

```sh
python3 scripts/play_store.py preflight --output build/play-store/approved-v1 \
  --state build/play-store/transaction.json --exclusive-access-confirmed
python3 scripts/play_store.py stage --output build/play-store/approved-v1 \
  --state build/play-store/transaction.json
```

After the operator explicitly confirms that there are no unrelated unsent or
in-review changes and that managed publishing is enabled:

```sh
python3 scripts/play_store.py commit --output build/play-store/approved-v1 \
  --state build/play-store/transaction.json \
  --console-clear-confirmed --managed-publishing-confirmed
```

One edit is retained in a private state file. Never remove it to bypass a failed
preflight. Stage validates all local files before writes and checks all 15 texts,
75 ordered image hashes, default language, existing video, other graphic types,
tracks and binary inventories before calling `edits.validate`.
Commit repeats verification and uses `ERROR_IF_IN_REVIEW`, so it cannot cancel
another review. An uncertain write remains blocked: inspect its retained edit,
then use `verify` to reconcile only if the whole batch actually completed.
There are no automatic write retries or automatic abandonment.

Commit submits the listing changes to Google's normal processing; it does not
prove review approval or immediate public availability. Unrelated pending
Console work cannot be exhaustively audited by this API: manual clearance before
commit is required, not an automated guarantee. Never infer that clearance from
a screenshot or from successful staging. The script cannot read or toggle
managed publishing: the operator must verify it remains enabled. It never clicks
"Publish changes"; with managed publishing enabled, Google controls review and
the operator retains the separate publication action. No binary/track/subscription,
default-language, contact-detail, icon or feature-graphic writes are permitted.

Technical references: [edits lifecycle](https://developers.google.com/android-publisher/edits),
[commit](https://developers.google.com/android-publisher/api-ref/rest/v3/edits/commit),
[locale codes](https://support.google.com/googleplay/android-developer/answer/9844778),
[image requirements](https://support.google.com/googleplay/android-developer/answer/9866151).
