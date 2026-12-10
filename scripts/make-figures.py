#!/usr/bin/env python3
"""Draws the report figures as SVG from numbers in evidence/ and renders PNG with headless Chrome."""
import json, subprocess, pathlib, sys
ROOT = pathlib.Path(__file__).resolve().parent.parent
OUT = ROOT / "evidence" / "figures"
CHROME = "/Applications/Google Chrome.app/Contents/MacOS/Google Chrome"

def m(f):
    d = json.load(open(ROOT / "evidence" / f))["metrics"]
    fr = d["http_req_failed"]
    return round(d["http_req_duration"]["p(95)"]), 100 * fr.get("value", fr.get("rate", 0))

FONT = "font-family='Apple SD Gothic Neo, Helvetica, sans-serif'"

def bars(title, sub, rows, ylabel, unit_fmt, w=900, h=420, ymax=None, fail_note=True):
    """rows: (label, value, note, color)"""
    ml, mr, mt, mb = 70, 20, 60, 90
    pw, ph = w - ml - mr, h - mt - mb
    ymax = ymax or max(r[1] for r in rows) * 1.18 or 1
    bw = pw / len(rows) * 0.58
    s = [f"<svg xmlns='http://www.w3.org/2000/svg' width='{w}' height='{h}' viewBox='0 0 {w} {h}' {FONT}>",
         f"<rect width='{w}' height='{h}' fill='white'/>",
         f"<text x='{ml}' y='26' font-size='17' font-weight='bold'>{title}</text>",
         f"<text x='{ml}' y='46' font-size='12' fill='#555'>{sub}</text>"]
    for i in range(5):
        v = ymax * i / 4; y = mt + ph - ph * i / 4
        s.append(f"<line x1='{ml}' y1='{y}' x2='{w-mr}' y2='{y}' stroke='#e3e3e3'/>")
        s.append(f"<text x='{ml-8}' y='{y+4}' font-size='11' text-anchor='end' fill='#555'>{unit_fmt(v)}</text>")
    s.append(f"<text x='14' y='{mt+ph/2}' font-size='11' fill='#555' transform='rotate(-90 14 {mt+ph/2})' text-anchor='middle'>{ylabel}</text>")
    for i, (lab, val, note, col) in enumerate(rows):
        x = ml + pw / len(rows) * (i + 0.5) - bw / 2
        bh = ph * val / ymax
        s.append(f"<rect x='{x}' y='{mt+ph-bh}' width='{bw}' height='{max(bh,1)}' fill='{col}'/>")
        s.append(f"<text x='{x+bw/2}' y='{mt+ph-bh-6}' font-size='12' text-anchor='middle' font-weight='bold'>{unit_fmt(val)}</text>")
        if note:
            s.append(f"<text x='{x+bw/2}' y='{mt+ph+16}' font-size='11' text-anchor='middle' fill='{col}'>{note}</text>")
        for j, part in enumerate(lab.split("|")):
            s.append(f"<text x='{x+bw/2}' y='{mt+ph+(34 if note else 20)+j*14}' font-size='11' text-anchor='middle'>{part}</text>")
    s.append("</svg>")
    return "\n".join(s)

def render(name, svg, w, h):
    p = OUT / f"{name}.svg"; p.write_text(svg)
    subprocess.run([CHROME, "--headless=new", "--disable-gpu", "--hide-scrollbars", f"--window-size={w},{h}",
                    f"--screenshot={OUT / (name + '.png')}", f"file://{p}"], check=True, capture_output=True)
    print("wrote", OUT / f"{name}.png")

# 1) 500 VU tuning runs: p95, with failure rate noted
runs = [("r3-200vu", "200 VU|기준"), ("r3-500vu", "500 VU|처음"), ("r3-500vu-lbfix", "500 VU|LB 한도 수정"),
        ("r3-500vu-pool30", "500 VU|풀 30"), ("r3-500vu-pool30-lbfix2", "풀 30|+LB 재수정"),
        ("r6-500vu-prescaled", "파드 6개|미리 확장"), ("r6-500vu-conc8", "동시 신청|8개 제한")]
rows = []
for f, lab in runs:
    p95, fail = m(f"k6/2026-12-10-{f}.json")
    col = "#c0392b" if fail > 1 else "#2e7d9a"
    rows.append((lab, p95, f"오류 {fail:.1f}%", col))
svg = bars("부하 시험 p95 응답시간 (ms)", "빨간색: 오류율 1% 초과 / 파란색: 오류 0%  (원본: evidence/k6/*.json)", rows, "p95 (ms)", lambda v: f"{v:,.0f}", w=980)
render("fig-load-p95", svg, 980, 420)

# 2) S1 error rate before/after
b = m("s1/before-1pod-json")[1]; a = m("s1/after-3pods-json")[1]; n = m("s1/2026-12-10-node.json")[1]
rows = [("파드 삭제|개선 전 (1파드)", b, "", "#c0392b"), ("파드 삭제|개선 후 (6파드+PDB)", a, "", "#2e7d9a"), ("워커 노드 차단|개선 후", n, "", "#2e7d9a")]
svg = bars("S1 장애 시험 오류율 (%)", "150 req/s 180초 고정 부하, 45초에 장애 주입  (원본: evidence/s1/)", rows, "오류율 (%)", lambda v: f"{v:.3f}".rstrip("0").rstrip(".") + "%" if v else "0%", w=700, ymax=20)
render("fig-s1-error", svg, 700, 420)

# 3) rebuild time
rows = [("destroy|전체", 84, "", "#8e8e93"), ("apply|VM 3대(병렬)", 46, "", "#2e7d9a"), ("apply|CKS 클러스터", 271, "", "#2e7d9a"),
        ("apply|LB(클러스터 뒤)", 21, "", "#2e7d9a"), ("metrics-server|설치", 35, "", "#d4a017")]
svg = bars("전체 재생성 단계별 소요 시간 (초)", "destroy 1m24s + apply 4m53s + 애드온 35s  (원본: evidence/rebuild/)", rows, "초", lambda v: f"{v:,.0f}s", w=800)
render("fig-rebuild-time", svg, 800, 420)
