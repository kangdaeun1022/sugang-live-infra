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

COVER = """# 인프라설계및구축

![단국대학교 교표](../evidence/figures/report-cover-emblem.png)

- **과목명** 인프라설계및구축
- **담당교수** 남재현교수님
- **학과** 컴퓨터공학과
- **학번** 32220018
- **이름** 강대운
- **제출일** 26.12.13
"""

TITLE = """# 인프라 설계 및 구축 최종 과제 보고서

## 0. 요약

정각에 접속이 몰리는 수강신청 연습 서비스를 Solid Cloud에 배포했다. 성능과 확장을 1순위, 가용성을 2순위로 두고 Terraform으로 Kubernetes 4노드, MySQL VM, Nginx LB 2대와 keepalived 가상 IP를 구성했다.

| 시험 | 주요 결과 |
|---|---|
| 부하와 캐시 | 500 VU에서 LB 연결 한도를 높이자 실패율이 6.32%에서 0%로 줄었다. S2에서는 전체 HTTP 요청을 1,100건에서 11,000건으로 늘려도 실패가 0건이었다. 정적 파일 캐시 적용 뒤 24,001건 중 12건만 앱에 도달했다. |
| 장애 | S1에서 파드를 3개 이상으로 늘리고 분산과 PDB를 적용한 뒤, 파드 삭제 시험 실패율이 16.34%에서 0%로 줄었다. LB의 VM 네트워크 단절 시험에서는 백업 LB가 가상 IP를 넘겨받았고 연속 실패 구간은 3.0초였다. |
| 복구 | binlog 연속 전송을 켠 MySQL 정상 중지 시험 3회에서 표식 기준 RPO는 0.000초였다. 중지 완료부터 임시 VM의 `/battle`이 HTTP 200을 반환하기까지 167.7~175.2초가 걸렸다. |

500 VU에서 신청 p95는 시험마다 1.68~10.5초로 달랐다. 좌석 쓰기가 한 행에 몰렸고, 컨트롤 플레인과 DB도 각각 한 대라 장애 시 수동 복구가 필요하다. 주요 장면은 4분 19초 분량의 `docs/demo.mp4`에 담았다.
"""

AI_USE = """# 9. AI 활용

## 9.1 사용 범위와 실행 규칙
과제 안내서, W9~W14 실습 자료와 기존 앱 문서를 참고하고 `CLAUDE.md`에 작업 규칙을 적었다. AI는 Terraform, cloud-init, Kubernetes 매니페스트와 시험 스크립트 초안에 사용했다. `terraform fmt`와 `validate`를 통과한 뒤 적용 전 `plan`에서 변경 대상을 확인했다. `apply`, `destroy`, `-replace`는 기본적으로 내가 실행했고, 캐시 시험과 LB 교체를 예외로 맡겼을 때는 AI가 `plan`에서 LB 자원만 바뀌는지 확인했고, 나는 커밋과 증거 파일로 적용 결과를 검토했다. 비밀 값은 Keychain에서 환경변수로 전달했다.

## 9.2 발견한 오류와 수정
| 사례 | 어떻게 확인하고 고쳤나 |
|---|---|
| NetworkPolicy 적용 후 간헐적 연결 실패 | 단일 HTTP 200 뒤 300 rps를 걸자 24%가 실패했다. LB 로그에서 타임아웃을 확인하고 노드 간 전달에 쓰는 파드 대역을 허용했다. 재시험에서 300 rps와 600 rps 모두 실패가 0건이었다. |
| 장애가 걸리지 않은 노드 시험 | 첫 실행에서는 런타임을 중지해도 컨테이너가 계속 요청을 처리했다. 노드와 LB 로그로 실제 차단 여부를 확인하고 차단 위치를 수정한 뒤 다시 시험했다. |
| binlog가 반영되지 않은 복구 | 덤프 복원만으로 성공처럼 보였으나, 사고 시점과 복구 후의 행 수가 달랐다. DB 이름 변경 뒤 필터가 적용되는 순서를 확인해 복구 스크립트를 고쳤다. |
| LB 장애 시간 집계 오류 | 1초 타임아웃을 시작 시각으로만 묶어 연속 장애를 단발 실패로 집계했다. keepalived 상태 전환 기록과 대조해 종료 시각까지 반영하도록 수정하고 다시 시험했다. |

## 9.3 결과 확인
S2의 반복 횟수, HTTP 요청 수, p95는 k6 JSON에서 확인하고 신청 결과는 MySQL 좌석 합계와 대조했다. 복구는 행 수와 표식을 비교해 확인했다. 가격은 AWS 공식 가격표로 대조했다. 실행 지침과 전체 오류 사례 24건은 제출물의 `ai-log.md`에 있다.
"""

LIMITS = """# 10. 한계와 향후 과제
| 항목 | 상태 | 다음 단계 |
|---|---|---|
| 좌석 한 행 `UPDATE` 직렬화 | 미해결, 신청 p95 불안정 | 앱을 바꿔 좌석 카운터를 Redis 등으로 분리하거나 접수 큐로 일괄 반영 |
| 컨트롤 플레인, DB 단일 구성 | 수용 위험 | DB 복제본, HA 컨트롤 플레인 (쿼터와 비용) |
| LB 두 대가 같은 네트워크, 가상 IP를 수동 지정 | 가상 IP 충돌 가능, 영역 장애는 못 막음 | 영역을 나눈 배치와 가상 IP 예약 |
| 외부 복사와 복구 | 시험에서 검증, 상시 전송 미구축 | binlog 연속 전송을 상시 서비스로 운영하고 큰 데이터로 RTO 재측정 |
| 모니터링 | 시험 후 Prometheus/Grafana 설치, 경보 규칙과 LB·DB 지표 수집은 없음 | LB 연결 수와 5xx 경보 추가 |
| 부하 생성기 1 vCPU | 현재 환경에서 실측한 최대 부하는 500 VU | 부하 생성기 증설로 1,000 VU 이상 측정 |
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
| 가용성 | > 99.9% | 200명 0.00% 실패. 500명은 처음 6.32%(LB 한도), 조치 뒤 0.00% | 조치 후 충족 |
| 지연 (전체 p95) | < 2 s | 200명 389~684 ms. 500명은 0.83~5.59 s | 200명 충족, 500명 일관성 없음 |
| 신청 정합성 | 초과 0건 | 정원 초과 신청 0건 (200명 63건, 500명 153건) | 충족 |
| 복구 (파드와 노드 장애) | < 0.1% | 파드 삭제 0.00%, 워커 노드 차단 0.004% | 충족 |

500명 시험에서 지연 SLO 충족 여부는 실행마다 달랐다. 좌석 한 행에 걸리는 `UPDATE`가 직렬화됐고 앱을 바꾸지 않고는 이 병목을 풀지 못했다.
"""


def format_word_heading(match: re.Match) -> str:
    start, properties, end = match.groups()
    # Word shows a black formatting mark beside paragraphs with these pagination options.
    properties = re.sub(r"<w:(?:keepNext|keepLines)\b[^>]*/>", "", properties)
    properties = re.sub(r"<w:color\b[^>]*/>", '<w:color w:val="000000" />', properties)
    return start + properties + end


def make_reference_docx(path: Path) -> None:
    """Patch pandoc's reference document for A4, Korean, black headings and compact tables."""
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
            if item.filename == "word/styles.xml":
                styles, count = re.subn(
                    r'(<w:style\b[^>]*w:styleId="Heading[1-9]"[^>]*>)(.*?)(</w:style>)',
                    format_word_heading,
                    data.decode(),
                    flags=re.S,
                )
                assert count == 9, "Expected nine heading styles in pandoc's reference.docx"
                data = styles.encode()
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
    s2_body = "\n".join(s2.split("\n")[1:]).strip("\n")
    s1_body = "\n".join(s1.split("\n")[1:]).strip("\n")
    s2_body = re.sub(r"^## ", "### ", s2_body, flags=re.M)
    s1_body = re.sub(r"^## ", "### ", s1_body, flags=re.M)
    ch4 = ("# 4. 부하 시험\n\n시험 수치의 원본은 모두 `evidence/`에 있다.\n\n"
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
    parts = [COVER, TITLE, req, des, bld, ch4, ch5, ch6, sec, ch8, AI_USE, LIMITS]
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
            "section#인프라설계및구축{break-after:page;break-inside:avoid;text-align:center;padding-top:9mm}"
            "section#인프라설계및구축 h1{border:0;margin:0;font-size:39pt}"
            "section#인프라설계및구축 img{margin:28mm auto 0;width:109mm;height:auto}"
            "section#인프라설계및구축 ul{width:79mm;margin:10mm auto 0;padding:0;list-style:none;text-align:left}"
            "section#인프라설계및구축 li{display:grid;grid-template-columns:28mm 1fr;gap:2mm;"
            "font-size:13pt;line-height:1.3;padding:2mm 0;border-bottom:1.3pt solid #214864}"
            "p:has(> img[src*='practice-site-login']) + p {text-align:center;font-size:10pt}"
            "h1,h2,h3{break-after:avoid}h1{border-bottom:2px solid #333;padding-bottom:4px}"
            "p,li{orphans:3;widows:3}img,pre.mermaid,tr{break-inside:avoid}img{max-width:72%;display:block;margin:6px auto}"
            "img[src*='fig-architecture']{max-width:88%}"
            "img[src*='/evidence/screens/']{width:48%;max-width:48%;display:inline-block;margin:0 0.5%;vertical-align:top}")
        subprocess.run(["pandoc", str(out / "r.md"), "-f", "gfm", "-t", "html5", "-s", "--section-divs",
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
