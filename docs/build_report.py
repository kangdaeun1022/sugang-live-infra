#!/usr/bin/env python3
"""Assemble docs/REPORT.md from the section files and render docs/REPORT.pdf and docs/REPORT.docx.

Mermaid blocks are rendered by mermaid.js (pinned CDN version) inside headless Chrome; the Markdown goes
through pandoc to HTML and headless Chrome prints the PDF. Run from anywhere: python3 docs/build_report.py
Use --no-pdf to only rebuild REPORT.md.
"""
import io
import re
import subprocess
import zipfile
import sys
import tempfile
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
DOCS = ROOT / "docs"
CHROME = "/Applications/Google Chrome.app/Contents/MacOS/Google Chrome"

TITLE = """# 인프라 설계 및 구축 최종 과제 보고서

sugang-live(수강신청 정각 몰림 연습 서비스)를 Solid Cloud에 올린 기록이다. 학번 32220018, 컴퓨터공학과. 소스와 증거는 README.md에 적은 저장소에 있다.

---

## 0. 요약

수강신청 연습 사이트는 정각 한 시점에 접속이 몰리는 서비스라 성능과 확장을 1순위, 가용성을 2순위로 놓았다. 작성자가 참여한 이전 팀 프로젝트를 컴퓨터공학과 학생회를 통해 신입생에게 배포해 보니, 2026년 활성 사용자 4.4천(Google Analytics)이 수강신청 시기 두 번에 몰렸다. Terraform으로 Kubernetes 클러스터(4노드), Nginx 로드밸런서 VM 2대(keepalived 가상 IP로 이중화), MySQL VM, 부하 생성기 VM을 만들고 앱을 배포했다. 앱은 과제 전에 만든 기존 프로젝트이고 이번 과제에서 새로 한 일은 인프라 설계, 구축, 측정, 시나리오 대응이다.

500명이 정각에 몰리는 시험에서 처음 6.32%가 실패했다. 원인은 LB 연결 한도(768)였고, 한도를 올리자 실패가 0%가 됐다. 이때 전체 p95는 1.94초, 오픈 1초 구간 요청률은 1,509 req/s였다. S2 최종 계측에서는 50 VU에서 500 VU로 늘리자 전체 HTTP 요청이 1,100건에서 11,000건으로 정확히 10배가 됐다. 실패는 0건과 0건, 500 VU 전체 p95는 907 ms였다. 정적 파일은 LB에서 캐시해서 같은 요청 24,001건 중 12건만 앱 파드에 닿았고, 파드 CPU 합계는 평균 701m에서 16m로 줄었다. 장애 시험(S1)에서는 파드가 1개일 때 파드 삭제로 31초 동안 요청 16.34%가 실패했고, 파드를 3개 이상 두고 PDB를 걸자 0%가 됐다. 워커 노드를 막아도 27,001건 중 1건만 실패했다. 같은 DB VM에서 71.5KB 덤프와 binlog를 재생하는 데 1.5초가 걸렸다. 비교한 두 테이블의 행 수(951/3,295)는 사고 시점과 같았다. Solid Cloud에서는 덤프와 binlog를 부하 생성기 VM에 복사해 두고 DB의 MySQL을 멈춘 뒤, 그 복사본만으로 임시 VM에 DB와 앱을 복구했다. 5초 주기로 복사했을 때는 두 시험 모두 신청 18건이 유실됐다. binlog를 실시간으로 전송하게 바꾸자 3회 모두 유실 0건, RPO 0초였고, MySQL 중지 완료부터 앱 응답까지 167.7~175.2초가 걸렸다. 정적 분석은 Trivy K8s 14건을 2건으로 줄였고 Gitleaks와 TFLint는 0건이다. 시험을 모두 마친 뒤 Prometheus와 Grafana를 설치해 부하 중 파드 CPU가 기록되는 것을 확인했다(6.3절). 구성, 부하, 장애 장면은 자막을 넣은 시연 영상 `docs/demo.mp4`(4분 19초)에 담았다.

남은 문제는 신청 쓰기다. 신청 쓰기가 좌석 한 행에 직렬화돼서 500명일 때 신청 p95가 시험마다 1.68~10.5초로 흔들렸고, 앱을 바꾸지 않고는 줄이지 못했다. LB는 두 대와 가상 IP로 이중화했다. 컨트롤 플레인과 DB는 각각 한 대라 장애 시 수동 복구가 필요하다.
"""

LIMITS = """# 10. 한계와 향후 과제
| 항목 | 상태 | 다음 단계 |
|---|---|---|
| 좌석 한 행 `UPDATE` 직렬화 | 미해결, 신청 p95 불안정 | 좌석 카운터를 Redis 등으로 분리하거나 접수 큐로 일괄 반영 (앱 변경 필요) |
| 컨트롤 플레인, DB 단일 구성 | 수용 위험 | DB 복제본, HA 컨트롤 플레인 (쿼터와 비용) |
| LB 두 대가 같은 네트워크, 가상 IP를 수동 지정 | 가상 IP 충돌 가능, 영역 장애는 못 막음 | 영역을 나눈 배치와 가상 IP 예약 |
| 외부 복사가 시험 스크립트로만 이뤄짐 | 상시 예약 없음 | cron 등으로 주기 복사, 큰 데이터로 RTO 재측정 |
| 모니터링 | 시험 후 Prometheus/Grafana 설치, 경보 규칙과 LB·DB 지표 수집은 없음 | LB 연결 수와 5xx 경보 추가 |
| 부하 생성기 1 vCPU | 500 VU가 측정 상한 | 부하 생성기 증설로 1,000 VU 이상 측정 |
| 반복성 | 500 VU 지연이 시험마다 흔들림 | 같은 조건으로 5회 이상 반복해 분산 보고 |
| 워커 IP 수동 입력 | 공급자 제약 | CloudStack API로 조회하는 스크립트 |
"""


def mermaid_to_html(md: str) -> str:
    """Turn ```mermaid blocks into <pre class="mermaid"> so mermaid.js renders them in headless Chrome."""
    return re.sub(r"```mermaid\n(.*?)```", lambda m: '<pre class="mermaid">\n' + m.group(1) + "</pre>", md, flags=re.S)


MERMAID_HEAD = (
    '<script type="module">import mermaid from "https://cdn.jsdelivr.net/npm/mermaid@11.4.1/dist/mermaid.esm.min.mjs";'
    'mermaid.initialize({startOnLoad:false,theme:"default",fontFamily:"Apple SD Gothic Neo, sans-serif"});for(const n of document.querySelectorAll("pre.mermaid")){try{await mermaid.run({nodes:[n]});}catch(e){n.textContent="diagram error: "+e;}}</script>'
)


def slice_h2(text: str, start: str, end: str | None = None) -> str:
    """Return the part of text from the heading line starting with `start` up to the next `## ` heading."""
    a = text.index(start)
    b = text.index("\n## ", a + 3) if end is None else text.index(end, a + 3)
    return text[a:b].rstrip() + "\n"


def retitle(block: str, new_title: str, demote: bool = False) -> str:
    lines = block.split("\n")
    lines[0] = new_title
    body = "\n".join(lines)
    if demote:  # scenario files: "## x" -> "### x"
        body = re.sub(r"^## ", "### ", body, flags=re.M)
    return body


SLO_RESULT = """## 6.2 달성 결과
| SLI | SLO | 결과 | 판정 |
|---|---|---|---|
| 가용성 | ≥ 99.9% | 200명 0.00% 실패. 500명은 처음 6.32%(LB 한도), 조치 뒤 0.00% | 조치 후 충족 |
| 지연 (전체 p95) | < 2 s | 200명 389~684 ms. 500명은 0.83~5.59 s | 200명 충족, 500명 일관성 없음 |
| 신청 정합성 | 초과 0건 | 정원 초과 신청 0건 (200명 63건, 500명 153건) | 충족 |
| 복구 (파드와 노드 장애) | < 0.1% | 파드 삭제 0.00%, 워커 노드 차단 0.004% | 충족 |

500명의 지연 SLO는 일관되게 지키지 못했다. 원인은 좌석 한 행에 걸리는 `UPDATE` 직렬화이고 앱을 바꾸지 않고는 풀지 못했다.
"""


def make_reference_docx(path: Path) -> None:
    """Patch pandoc's default reference.docx: A4 page, Korean language, gridded compact tables."""
    default = subprocess.run(["pandoc", "--print-default-data-file", "reference.docx"],
                             check=True, capture_output=True).stdout
    border = "".join(f'<w:{s} w:val="single" w:sz="4" w:space="0" w:color="999999"/>'
                     for s in ("top", "left", "bottom", "right", "insideH", "insideV"))
    patches = {
        "word/styles.xml": [
            ('w:eastAsia="zh-CN"', 'w:eastAsia="ko-KR"'),
            ('<w:sz w:val="24" />\n        <w:szCs w:val="24" />', '<w:sz w:val="21" />\n        <w:szCs w:val="21" />'),
            ('<w:qFormat />\n    <w:tblPr>',
             '<w:qFormat />\n    <w:pPr><w:spacing w:before="20" w:after="20" w:line="240" w:lineRule="auto"/></w:pPr>'
             '<w:rPr><w:sz w:val="18"/><w:szCs w:val="18"/></w:rPr>\n    <w:tblPr>'),
            ('<w:tblInd w:w="0" w:type="dxa" />', f'<w:tblInd w:w="0" w:type="dxa" /><w:tblBorders>{border}</w:tblBorders>'),
        ],
        "word/document.xml": [
            ("</w:footnotePr>", '</w:footnotePr><w:pgSz w:w="11906" w:h="16838"/><w:pgMar w:top="1134" w:right="1134" '
             'w:bottom="1134" w:left="1134" w:header="567" w:footer="567" w:gutter="0"/>'),
        ],
    }
    with zipfile.ZipFile(io.BytesIO(default)) as src, zipfile.ZipFile(path, "w", zipfile.ZIP_DEFLATED) as dst:
        for item in src.infolist():
            data = src.read(item)
            for old, new in patches.get(item.filename, []):
                text = data.decode()
                assert text.count(old) == 1, f"reference.docx patch target changed: {item.filename}: {old[:40]}"
                data = text.replace(old, new).encode()
            dst.writestr(item, data)


def main() -> None:
    req = (DOCS / "requirements.md").read_text()
    des = (DOCS / "design.md").read_text()
    bld = (DOCS / "build.md").read_text()
    ops = (DOCS / "operations.md").read_text()
    sec = (DOCS / "security.md").read_text()
    biz = (DOCS / "business.md").read_text()
    s1 = (ROOT / "scenarios" / "S1-failure.md").read_text()
    s2 = (ROOT / "scenarios" / "S2-growth.md").read_text()
    ai = (ROOT / "ai-log.md").read_text()
    ai = re.sub(r"^# .*\n", "", ai, count=1, flags=re.M)
    for en, ko in [("Working rules given to the AI", "9.1 AI에게 준 지침"), ("What the AI did", "9.2 AI가 한 일"),
                   ("Where the AI was wrong (and how I caught it)", "9.3 AI의 실수와 발견 방법"),
                   ("How I checked AI output", "9.4 결과 검증 방법")]:
        ai = ai.replace("## " + en, "## " + ko)

    s2_body = "\n".join(s2.split("\n")[1:]).strip("\n")
    s1_body = "\n".join(s1.split("\n")[1:]).strip("\n")
    s2_body = re.sub(r"^## ", "### ", s2_body, flags=re.M)
    s1_body = re.sub(r"^## ", "### ", s1_body, flags=re.M)
    ch4 = ("# 4. 부하 시험\n\n모든 수치의 원본은 `evidence/` 아래 파일이다.\n\n"
           + retitle(slice_h2(ops, "## 4.2 부하 시험 결과"), "## 4.1 기준선과 500명 시험") + "\n"
           + "## 4.2 시나리오 S2: 성장 대응\n\n" + s2_body + "\n")
    ch5 = ("# 5. 장애 시험\n\n"
           + retitle(slice_h2(ops, "## 4.3 장애 시험"), "## 5.1 결과 요약") + "\n"
           + "## 5.2 시나리오 S1: 장애 (파드와 워커 노드 상실)\n\n" + s1_body + "\n\n"
           + retitle(slice_h2(ops, "## 4.4 백업과 복구"), "## 5.3 백업과 시점 복구") + "\n")
    ch6 = ("# 6. 목표 달성 여부\n\n" + retitle(slice_h2(ops, "## 4.1 SLI/SLO"), "## 6.1 SLI/SLO 정의") + "\n" + SLO_RESULT + "\n"
           + retitle(ops[ops.index("## 4.6 모니터링"):].rstrip() + "\n", "## 6.3 모니터링") + "\n")
    cost = retitle(slice_h2(ops, "## 4.5 비용"), "## 8.3 공식 가격표 기준 비용")
    ch8 = ("# 8. 비용과 확장\n\n"
           + retitle(slice_h2(biz, "## 7.1"), "## 8.1 문제 정의와 차별점") + "\n"
           + retitle(slice_h2(biz, "## 7.2"), "## 8.2 상용화 시나리오") + "\n"
           + cost + "\n"
           + retitle(slice_h2(biz, "## 7.3"), "## 8.4 운영 구성별 월 비용").replace("`docs/operations.md` 4.5절", "8.3절") + "\n"
           + retitle(biz[biz.index("## 7.4"):biz.index("## 7.5")].rstrip() + "\n", "## 8.5 확장 로드맵과 위험") + "\n")
    ch9 = "# 9. AI 활용\n" + ai
    parts = [TITLE, req, des, bld, ch4, ch5, ch6, sec, ch8, ch9, LIMITS]
    report = "\n\n".join(parts)
    rebuild = DOCS / "rebuild_result.txt"
    report = report.replace("REBUILD_RESULT", rebuild.read_text().strip() if rebuild.exists() else "아직 실측하지 않았다. 부분 재생성은 위 표에 실측했다(VM 1대 22 s, LB 교체 22 s, 클러스터 포함 전체 apply 4 m 53 s). destroy부터 서비스 응답까지의 전 구간 시간은 미측정이다.")
    (DOCS / "REPORT.md").write_text(report)
    print("REPORT.md:", len(report), "chars")
    if "--no-pdf" in sys.argv:
        return
    with tempfile.TemporaryDirectory() as td:
        out = Path(td)
        markdown = mermaid_to_html(report)
        (out / "r.md").write_text(markdown.replace("](../evidence/", f"]({ROOT}/evidence/"))
        (out / "head.html").write_text(MERMAID_HEAD if markdown != report else "")
        (out / "r.css").write_text(
            "body{font-family:-apple-system,'Apple SD Gothic Neo',sans-serif;font-size:11pt;line-height:1.5;"
            "max-width:900px;margin:0 auto;padding:0 12px}"
            "table{border-collapse:collapse;font-size:9.5pt;margin:8px 0;width:100%}thead{display:table-header-group}"
            "th,td{border:0;border-bottom:1px solid #ccc;padding:4px 6px;vertical-align:top;text-align:left}"
            "th{border-bottom:2px solid #444;font-weight:bold}"
            "code{background:none;font-family:Menlo,monospace;font-size:9pt;color:#222}"
            "pre{background:none;border-left:3px solid #ccc;padding:2px 10px;overflow-x:auto}"
            "@page{size:A4;margin:16mm}"
            "h1,h2,h3{break-after:avoid}h1{border-bottom:2px solid #333;padding-bottom:4px}"
            "p,li{orphans:3;widows:3}img,pre.mermaid,tr{break-inside:avoid}img{max-width:72%;display:block;margin:6px auto}"
            "img[src*='fig-architecture']{max-width:88%}"
            "img[src*='/evidence/screens/']{width:48%;max-width:48%;display:inline-block;margin:0 0.5%;vertical-align:top}")
        subprocess.run(["pandoc", str(out / "r.md"), "-f", "gfm", "-t", "html5", "-s",
                        "--metadata", "pagetitle=최종 과제 보고서", "-c", "r.css", "-H", str(out / "head.html"),
                        "--resource-path", str(out), "-o", str(out / "r.html")], check=True)
        pdf = out / "REPORT.pdf"
        subprocess.run(
            [CHROME, "--headless=new", "--disable-gpu", "--disable-background-networking",
             "--no-pdf-header-footer", "--prefer-css-page-size", "--virtual-time-budget=30000",
             f"--user-data-dir={out / 'chrome'}", f"--print-to-pdf={pdf}", (out / "r.html").as_uri()],
            check=True, capture_output=True,
        )
        (DOCS / "REPORT.pdf").write_bytes(pdf.read_bytes())
        print("REPORT.pdf written")
        # Word copy for convenience; PDF and Markdown are the submitted formats.
        ref = out / "ref.docx"
        make_reference_docx(ref)
        subprocess.run(["pandoc", str(out / "r.md"), "-f", "gfm", "-t", "docx", "--reference-doc", str(ref),
                        "--resource-path", str(DOCS), "-o", str(DOCS / "REPORT.docx")], check=True)
        print("REPORT.docx written")


if __name__ == "__main__":
    main()
