#!/usr/bin/env bash
set -euo pipefail
shopt -s globstar nullglob

exec 9>build/.report.lock
flock 9
stage=$(mktemp -d "$PWD/build/.report.XXXXXX")
trap 'rm -rf -- "$stage"' EXIT

render_figures() {
    mkdir -p "$stage/figures" "$stage/plantuml"
    local source relative output
    local rendered
    for source in figures/uml/**/*.puml; do
        echo "PlantUML → PDF  $source"
        java -Djava.awt.headless=true -jar /opt/plantuml.jar \
            -charset UTF-8 -tsvg -failfast2 -stdrpt -o "$stage/plantuml" "$source"
        rendered=("$stage/plantuml/"*.svg)
        if (( ${#rendered[@]} != 1 )); then
            echo "每个 .puml 文件必须生成一张图。$source" >&2
            return 1
        fi
        relative=${source#figures/uml/}
        output="$stage/figures/${relative%.puml}.pdf"
        mkdir -p -- "$(dirname -- "$output")"
        rsvg-convert --format=pdf --output="$output" "${rendered[0]}"
        rm -- "${rendered[0]}"
    done

    for source in figures/svg/**/*.svg; do
        relative=${source#figures/svg/}
        output="$stage/figures/${relative%.svg}.pdf"
        if [[ -e "$output" ]]; then
            echo "SVG 与 PlantUML 的输出路径重复。$source" >&2
            return 1
        fi
        echo "SVG → PDF  $source"
        mkdir -p -- "$(dirname -- "$output")"
        rsvg-convert --format=pdf --output="$output" "$source"
    done
    rm -rf -- build/figures
    mv -- "$stage/figures" build/figures
}

check_pdf() {
    mkdir -- "$stage/preview"
    local preview="$stage/preview"
    pdfinfo build/main.pdf > "$preview/pdfinfo.txt"
    pdffonts build/main.pdf > "$preview/fonts.txt"
    pdftotext -layout build/main.pdf "$preview/text.txt"
    pdftoppm -r "${AICAMERA_REPORT_DPI:-140}" -png build/main.pdf "$preview/page"

    local page_count
    page_count=$(awk '$1 == "Pages:" { print $2 }' "$preview/pdfinfo.txt")
    local pages=("$preview/"page-*.png)
    if [[ -z "$page_count" || ${#pages[@]} -ne "$page_count" ]]; then
        echo '逐页 PNG 数量与 PDF 页数不一致。' >&2
        return 1
    fi
    rm -rf -- build/preview
    mv -- "$preview" build/preview
    echo "已渲染 ${page_count} 页。查看 build/preview/ 中的逐页 PNG 和文本、字体、页面信息。"

    if [[ ! -s build/main.log ]]; then
        echo '缺少编译日志 build/main.log，请重新编译。' >&2
        return 1
    fi
    if grep -nE 'Missing character:|([Cc]itation|[Rr]eference).*undefined|undefined (references|citations)|Overfull \\[hv]box' build/main.log; then
        echo '编译日志存在缺字、未解析引用或溢出，请修复后重新编译。' >&2
        return 1
    fi
}

case ${1:-} in
    build)
        render_figures
        # XeLaTeX writes a separate .aux file for each \include.
        while IFS= read -r -d '' directory; do
            mkdir -p -- "build/latex/$directory"
        done < <(find . -path './build' -prune -o -type f -name '*.tex' -printf '%h\0')
        latexmk main.tex
        cp -- build/latex/main.log "$stage/main.log"
        cp -- build/latex/main.pdf "$stage/main.pdf"
        mv -- "$stage/main.log" "$stage/main.pdf" build/
        echo '报告已编译到 build/main.pdf。'
        ;;
    check)
        check_pdf
        ;;
    *)
        echo '请运行 ./scripts/build.sh 或 ./scripts/check-pdf.sh。' >&2
        exit 2
        ;;
esac
