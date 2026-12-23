#!/usr/bin/env python3
"""Validate i18n source tables: missing/extra/stale keys, placeholders, plurals, leftover Hangul, length limits.

Usage:
  python3 tools/i18n/check.py
"""
import hashlib
import json
import os
import re
import subprocess
import sys

REPO_ROOT = os.path.abspath(os.path.join(os.path.dirname(__file__), '..', '..'))
I18N_DIR = os.path.join(REPO_ROOT, 'i18n')
CONFIG_PATH = os.path.join(I18N_DIR, 'config.json')
EXERCISES_TSV = os.path.join(I18N_DIR, 'exercises.tsv')

HANGUL_RE = re.compile(r'[\uac00-\ud7a3\u3131-\u3163]')
PLACEHOLDER_RE = re.compile(r'%(?:\d+\$)?[-#+ 0,(]*\d*(?:\.\d+)?[a-zA-Z]')


def src_hash(obj) -> str:
    raw = obj if isinstance(obj, str) else json.dumps(obj, ensure_ascii=False, sort_keys=True)
    return hashlib.sha256(raw.encode('utf-8')).hexdigest()[:8]


def placeholders(text: str):
    return sorted(PLACEHOLDER_RE.findall(text.replace('%%', '')))


def main():
    errors = []
    warnings = []
    cfg = json.load(open(CONFIG_PATH, encoding='utf-8'))
    ko = json.load(open(os.path.join(I18N_DIR, 'ko.json'), encoding='utf-8'))
    ko_strings = ko.get('strings', {})
    ko_plurals = ko.get('plurals', {})
    allowed_hangul = set(cfg.get('allowedHangulKeys', []))
    plural_forms = cfg['pluralForms']

    for lang in cfg['languages']:
        if lang == 'ko':
            continue
        path = os.path.join(I18N_DIR, f'{lang}.json')
        if not os.path.isfile(path):
            errors.append(f'Missing language file: i18n/{lang}.json')
            continue
        data = json.load(open(path, encoding='utf-8'))
        t_strings = data.get('strings', {})
        t_plurals = data.get('plurals', {})

        # 1. Missing / stale / placeholder / Hangul / length checks for strings
        for key, meta in ko_strings.items():
            scope = meta.get('scope')
            if scope == 'lab' and lang not in ('ko', 'en'):
                continue
            if key not in t_strings:
                errors.append(f'[{lang}] Missing string key: {key}')
                continue
            entry = t_strings[key]
            text = entry.get('text', '')
            if not text.strip() and meta['text'].strip():
                errors.append(f'[{lang}] Empty translation for {key}')
            expected_hash = src_hash(meta['text'])
            if entry.get('srcHash') != expected_hash:
                errors.append(f'[{lang}] Stale translation for {key} (srcHash={entry.get("srcHash")} != {expected_hash})')
            if placeholders(meta['text']) != placeholders(text):
                errors.append(f'[{lang}] Placeholder mismatch for {key}: ko={placeholders(meta["text"])} vs {lang}={placeholders(text)}')
            if key not in allowed_hangul and HANGUL_RE.search(text):
                errors.append(f'[{lang}] Leftover Hangul in {key}: {text!r}')
            if key in cfg.get('quantityStrings', []) and 'one' in plural_forms[lang]:
                one = entry.get('one', '')
                if not one or placeholders(one) != placeholders(meta['text']) or HANGUL_RE.search(one):
                    errors.append(f'[{lang}] Invalid singular variant for {key}')
            max_chars = meta.get('maxChars')
            if max_chars and len(text) > max_chars:
                warnings.append(f'[{lang}] Length {len(text)} > maxChars {max_chars} for {key}: {text!r}')

        # Extra keys
        for key in t_strings:
            if key not in ko_strings:
                errors.append(f'[{lang}] Extra/orphan string key: {key}')

        # 2. Plurals
        req_forms = plural_forms[lang]
        for key, meta in ko_plurals.items():
            scope = meta.get('scope')
            if scope == 'lab' and lang not in ('ko', 'en'):
                continue
            if key not in t_plurals:
                errors.append(f'[{lang}] Missing plural key: {key}')
                continue
            entry = t_plurals[key]
            ko_forms = {q: meta[q] for q in ('zero', 'one', 'two', 'few', 'many', 'other') if q in meta}
            expected_hash = src_hash(ko_forms)
            if entry.get('srcHash') != expected_hash:
                errors.append(f'[{lang}] Stale plural for {key}')
            ko_ph = placeholders(meta['other'])
            for q in req_forms:
                if q not in entry or not entry[q].strip():
                    errors.append(f'[{lang}] Missing plural form "{q}" for {key}')
                    continue
                if placeholders(entry[q]) != ko_ph:
                    errors.append(f'[{lang}] Plural placeholder mismatch for {key}[{q}]')
                if HANGUL_RE.search(entry[q]):
                    errors.append(f'[{lang}] Leftover Hangul in plural {key}[{q}]: {entry[q]!r}')

        for key in t_plurals:
            if key not in ko_plurals:
                errors.append(f'[{lang}] Extra/orphan plural key: {key}')

    # 3. Exercises TSV check (if present)
    if os.path.isfile(EXERCISES_TSV):
        with open(EXERCISES_TSV, encoding='utf-8') as fh:
            header = None
            seen_ids = set()
            for idx, raw in enumerate(fh, 1):
                line = raw.rstrip('\n')
                if not line or line.startswith('#'):
                    continue
                parts = line.split('\t')
                if header is None:
                    header = parts
                    continue
                ex_id = parts[0]
                if ex_id in seen_ids:
                    errors.append(f'[exercises.tsv:{idx}] Duplicate exercise id: {ex_id}')
                seen_ids.add(ex_id)
                for col, val in zip(header[1:], parts[1:]):
                    if col in cfg['languages'] and col != 'ko':
                        if not val.strip():
                            errors.append(f'[exercises.tsv] Missing {col} name for {ex_id}')
                        elif HANGUL_RE.search(val):
                            errors.append(f'[exercises.tsv] Leftover Hangul in {col} name for {ex_id}: {val!r}')

    # 4. Verify generated files are in sync
    gen = subprocess.run([sys.executable, os.path.join(REPO_ROOT, 'tools', 'i18n', 'generate.py'), '--check'],
                         capture_output=True, text=True)
    if gen.returncode != 0:
        errors.append(gen.stderr.strip() or gen.stdout.strip())

    if warnings:
        print(f'WARNINGS ({len(warnings)}):')
        for w in warnings[:25]:
            print('  ' + w)
    if errors:
        print(f'FAIL: {len(errors)} i18n validation error(s):', file=sys.stderr)
        for e in errors[:50]:
            print('  ' + e, file=sys.stderr)
        return 1
    print(f'OK: i18n validated ({len(ko_strings)} strings, {len(ko_plurals)} plurals, languages={cfg["languages"]})')
    return 0


if __name__ == '__main__':
    sys.exit(main())
