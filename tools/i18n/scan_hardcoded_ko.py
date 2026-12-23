#!/usr/bin/env python3
"""Scan app UI sources for hard-coded Korean string literals and manage i18n/hardcoded_ko_baseline.tsv.

Usage:
  python3 tools/i18n/scan_hardcoded_ko.py --check
  python3 tools/i18n/scan_hardcoded_ko.py --update
"""
import argparse
import collections
import glob
import os
import re
import sys

HANGUL = re.compile(r'[\uac00-\ud7a3\u3131-\u3163]')
LOG_LINE = re.compile(r'\b(Log\.[vdiwe]|println)\s*\(')

REPO_ROOT = os.path.abspath(os.path.join(os.path.dirname(__file__), '..', '..'))
BASELINE_PATH = os.path.join(REPO_ROOT, 'i18n', 'hardcoded_ko_baseline.tsv')


def escape_field(text: str) -> str:
    return text.replace('\\', '\\\\').replace('\t', '\\t').replace('\n', '\\n').replace('\r', '')


def scan_kotlin(src: str):
    """Extract string literals containing Hangul, skipping comments and Log/println calls."""
    n = len(src)
    i = 0
    results = []

    def read_string(start: int):
        is_raw = src.startswith('"""', start)
        q = 3 if is_raw else 1
        j = start + q
        buf = []
        while j < n:
            if src.startswith('"""' if is_raw else '"', j):
                j += q
                break
            if not is_raw and src[j] == '\\' and j + 1 < n:
                nxt = src[j + 1]
                if nxt == 'u' and j + 6 <= n:
                    try:
                        buf.append(chr(int(src[j + 2:j + 6], 16)))
                        j += 6
                        continue
                    except ValueError:
                        pass
                buf.append({'n': '\n', 't': '\t', 'r': '\r'}.get(nxt, nxt))
                j += 2
                continue
            if src.startswith('${', j):
                k = j + 2
                depth = 1
                while k < n and depth > 0:
                    if src[k] == '"':
                        k = read_string(k)
                        continue
                    if src[k] == '{':
                        depth += 1
                    elif src[k] == '}':
                        depth -= 1
                    k += 1
                buf.append('${...}')
                j = k
                continue
            buf.append(src[j])
            j += 1
        line_start = src.rfind('\n', 0, start) + 1
        prefix = src[line_start:start]
        text = ''.join(buf)
        if HANGUL.search(text) and not LOG_LINE.search(prefix):
            line_no = src.count('\n', 0, start) + 1
            results.append((line_no, text))
        return j

    while i < n:
        if src.startswith('//', i):
            nl = src.find('\n', i)
            i = n if nl < 0 else nl + 1
        elif src.startswith('/*', i):
            depth = 1
            i += 2
            while i < n and depth > 0:
                if src.startswith('/*', i):
                    depth += 1
                    i += 2
                elif src.startswith('*/', i):
                    depth -= 1
                    i += 2
                else:
                    i += 1
        elif src[i] == '"':
            # lab("한글", "English") is the laboratory screens' two-language pair, not a hard-coded string.
            paired = src[max(0, i - 4):i] == 'lab('
            before = len(results)
            i = read_string(i)
            if paired:
                del results[before:]
        elif src[i] == "'":
            if i + 1 < n and src[i + 1] == '\\':
                i += 3
            else:
                i += 2
        else:
            i += 1
    return results


def scan_html(src: str):
    """Extract Hangul text nodes and JS string literals from viewer HTML, skipping comments."""
    cleaned = re.sub(r'<!--.*?-->|/\*.*?\*/', lambda m: '\n' * m.group(0).count('\n'), src, flags=re.S)
    results = []
    for idx, line in enumerate(cleaned.splitlines(), start=1):
        code = re.sub(r'(^|[;{}\s])//.*$', r'\1', line)
        for m in re.finditer(r'"((?:[^"\\]|\\.)*)"|\'((?:[^\'\\]|\\.)*)\'|`((?:[^`\\]|\\.)*)`|>([^<>"\'`{}]*[\uac00-\ud7a3][^<>"\'`{}]*)<', code):
            txt = next(g for g in m.groups() if g is not None).strip()
            if txt and HANGUL.search(txt):
                results.append((idx, txt))
    return results


def iter_target_files(repo_root: str):
    files = []
    for mod in ('phone', 'wear', 'updates'):
        files.extend(glob.glob(os.path.join(repo_root, mod, 'src', 'main', '**', '*.kt'), recursive=True))
    for html in ('index.html', 'human_stats.html'):
        p = os.path.join(repo_root, 'tools', 'viewer3d', html)
        if os.path.isfile(p):
            files.append(p)
    # LabCoreText.kt is the Korean-to-English table itself.
    return sorted(f for f in files if not f.endswith('LabCoreText.kt'))


def scan_repo(repo_root: str):
    counts = collections.Counter()
    samples = {}
    for path in iter_target_files(repo_root):
        rel = os.path.relpath(path, repo_root).replace(os.sep, '/')
        src = open(path, encoding='utf-8').read()
        hits = scan_html(src) if rel.endswith('.html') else scan_kotlin(src)
        for line_no, text in hits:
            key = (rel, escape_field(text))
            counts[key] += 1
            samples.setdefault(key, line_no)
    return counts, samples


def load_baseline(path: str):
    baseline = {}
    if not os.path.isfile(path):
        return baseline
    with open(path, encoding='utf-8') as fh:
        for raw in fh:
            line = raw.rstrip('\n')
            if not line or line.startswith('#'):
                continue
            rel, count_s, escaped = line.split('\t', 2)
            baseline[(rel, escaped)] = int(count_s)
    return baseline


def write_baseline(path: str, counts):
    os.makedirs(os.path.dirname(path), exist_ok=True)
    with open(path, 'w', encoding='utf-8', newline='\n') as fh:
        fh.write('# Hard-coded Korean string baseline (path\\tcount\\ttext). Shrink as UI strings move to i18n.\n')
        for (rel, escaped), count in sorted(counts.items()):
            fh.write(f'{rel}\t{count}\t{escaped}\n')


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument('--update', action='store_true', help='Write current scan counts to baseline')
    ap.add_argument('--check', action='store_true', help='Fail if any new or increased Korean literal is found')
    args = ap.parse_args()

    counts, samples = scan_repo(REPO_ROOT)
    if args.update:
        write_baseline(BASELINE_PATH, counts)
        print(f'Updated {BASELINE_PATH}: {len(counts)} unique entries, {sum(counts.values())} occurrences')
        return 0

    baseline = load_baseline(BASELINE_PATH)
    violations = []
    for key, count in sorted(counts.items()):
        allowed = baseline.get(key, 0)
        if count > allowed:
            rel, escaped = key
            violations.append(f'{rel}:{samples[key]} (count {count} > allowed {allowed}): {escaped}')
    if violations:
        print(f'FAIL: {len(violations)} new/increased hard-coded Korean string(s) found:', file=sys.stderr)
        for v in violations[:40]:
            print('  ' + v, file=sys.stderr)
        return 1
    print(f'OK: {len(counts)} entries ({sum(counts.values())} occurrences), all within baseline ({sum(baseline.values())})')
    return 0


if __name__ == '__main__':
    sys.exit(main())
