# TASK_CONTEXT — scan2tex

## 1. Общее описание проекта
`scan2tex` — CLI-конвейер на Java 21 для преобразования отсканированных книг (PDF или набор изображений) в структурированный **PRImA PAGE XML**, точечного исправления распознанного текста через JSON-патчи и последующей генерации/компиляции типографского проекта **LuaLaTeX** (`main.pdf`).

Репозиторий: `https://github.com/itspec-ru/scan2tex-gemeni.git`

---

## 2. Актуальное состояние кодовой базы (Milestone: DeepSeek Book-Mode Merge)
В проект полностью интегрированы и верифицированы улучшения из ветки/бандла `deepseek`:

* **Генератор LuaLaTeX (`LuaLaTeXGenerator.java`):**
  * **Режим `BOOK`:** автоматическая вёрстка обложки на странице 1 (если присутствует единственный `ImageRegion` — полноразмерный вывод без колонтитулов), склейка мягких и дефисных переносов между строками (`joinLinesForBook`), типографская обработка неразрывных пробелов (`\u00A0` $\rightarrow$ `~`) и удаление мягких переносов (`\u00AD`).
  * **Структура и отступы:** учёт `firstLineIndentMm` из профиля, подавление красной строки после заголовков (`prevWasHeading`), настройка `\tracinglostchars=0` и `\emergencystretch=3em`, классификация блоков по `subType` (`heading`, `header`, `footnote`) и геометрическая эвристика центрированных блоков (`looksCentered`).
  * **Режим `LAYOUT`:** переведён на фоновую подложку (`eso-pic` + `tikzpicture`) с динамическим расчётом кегля по высоте текстового блока.
  * **Диагностика:** `BuildResult` возвращает список `warnings` о недостающих ассетах.
* **Сборка TeX (`BuildTexCommand.java`):**
  * Добавлен многопроходный запуск `lualatex` (`--max-passes`, по умолчанию `3`) с проверкой необходимости повторной компиляции по `main.log`.
  * Источник ассетов (`assetsSource`) жёстко зафиксирован на `01_preprocessed`, где хранятся вырезанные кропы `page_XXXX_img_YY.png` (использование `01_straightened` приводило к потере изображений в финальном PDF, так как каталог создаётся пустым на этапе `init`).
* **Постраничные патчи (`PatchFile.java`, `PatchApplier.java`, `PatchCommand.java`, `ConfigLoader.java`):**
  * Корректировка регулярных ошибок OCR переведена с единого файла `patches.json` на постраничные файлы `patches/page_XXXX.json` (для каждой страницы — свой файл, применяемый при повторных попытках распознавания).
  * В `PatchFile` добавлены поля `page` и `manualEdit` (признак ручной правки).
  * `OcrCommand` после распознавания каждой страницы создаёт или перезаписывает `patches/page_XXXX.json` (`ConfigLoader.syncPagePatchAfterOcr`); если в файле присутствует `manualEdit: true`, файл **не перезаписывается** при повторной операции OCR.
  * `PatchCommand` по умолчанию читает папку `<work-dir>/patches` (с сохранением обратной совместимости при явной передаче файла через `--patches`).
  * В `PatchApplier` добавлена нормализация пробелов и `\u00A0`, fallback по пересечению площадей (`IoU >= 0.5`) при проверке `BoundingBoxMm`, а также поддержка правил как с указанным `page == pageNum`, так и с опущенным `page` (`0`) в постраничных файлах.
* **OCR и конфигурация (`OcrCommand.java`, `TesseractOcrEngine.java`, `ConfigLoader.java`):**
  * `OcrCommand` поддерживает оба шаблона имён (`page_XXXX_clean.png` и `page_XXXX.png`), автоматически выбирает `01_straightened` при наличии с откатом на `01_preprocessed`, а также корректно наследует `dpi` из `book-config.json` или `LayoutProfile`.
  * `TesseractOcrEngine` фильтрует вырожденные нулевые `baseline` и корректно обрабатывает пустые списки `imageRegions`.
  * `ConfigLoader` поддерживает fallback-поиск профилей в `profiles/<id>.json` и защищён от `null` в секции `typography` при вызове `resolveEffectiveProfile`.
* **Сравнение PDF и сканов (`CompareCommand.java`, `PdfCompareService.java`, `org.scan2tex.core.compare`):**
  * Выделен отдельный модульный пакет `org.scan2tex.core.compare` и отдельная CLI-подкоманда `compare` в `Scan2TexCli`.
  * Опции подкоманды позволяют выбирать рабочую директорию (`-w/--work-dir`), путь к PDF (`--pdf`, по умолчанию `04_tex_project/main.pdf`), каталог сканов (`--scans-dir`, по умолчанию `01_straightened` с откатом на `01_preprocessed`), выходной каталог (`-o/--output`, по умолчанию `05_compare`), DPI рендера (`--dpi`), прозрачность наложения (`--alpha`) и диапазон страниц (`PageRangeOption`).
  * Для каждой страницы: рендерит страницу PDF в PNG через Apache PDFBox, копирует/масштабирует соответствующий скан, формирует изображение наложения (скан + полупрозрачный/цветовой слой PDF для визуализации смещений) и генерирует HTML-отчёт (`index.html`) с тремя вариантами рядом (скан, рендер PDF, наложение).
* **Инжест и инициализация (`InitCommand.java`, `PageIngestor.java`, `ImagePreprocessor.java`):**
  * `InitCommand` сразу создаёт полную структуру рабочих подкаталогов (`01_images`, `01_preprocessed`, `01_straightened`, `02_pagexml_raw`, `patches`, `03_pagexml_patched`, `04_tex_project/{pages,assets}`, `05_compare`, `debug_preproc`, `debug_lines`).
  * В `PageIngestor` порог допустимого отклонения размеров страницы при масштабировании ужесточён с $10\%$ до $3\%$ (`0.03`).
  * В `ImagePreprocessor` добавлен прямой путь чтения `TYPE_BYTE_GRAY` без лишней конвертации в BGR и разделена интерполяция при повороте (`INTER_CUBIC` для RGB, `INTER_LINEAR` для одноканальных изображений).

---

## 3. Структура рабочей директории книги (`--work-dir`)
```text
work/<book_id>/
├── book-config.json          # Конфигурация книги (профиль, DPI, языки OCR, переопределения стилей)
├── patches/                  # Постраничные файлы коррекции регулярных OCR-ошибок
│   └── page_XXXX.json        # Правила страницы + признак ручной правки (manualEdit)
├── 01_images/                # Исходные страницы, извлечённые из PDF или скопированные со сканов
├── 01_preprocessed/          # Предобработанные страницы, page_XXXX_meta.json и кропы page_XXXX_img_YY.png
├── 01_straightened/          # Выпрямленные страницы (page_XXXX_clean.png)
├── 02_pagexml_raw/           # Сырой PRImA PAGE XML после Tesseract OCR
├── 03_pagexml_patched/       # PAGE XML после применения постраничных патчей из patches/page_XXXX.json
├── 04_tex_project/           # Сгенерированный проект LuaLaTeX
│   ├── main.tex
│   ├── pages/page_XXXX.tex
│   └── assets/               # Иллюстрации, скопированные из 01_preprocessed
├── 05_compare/               # HTML-отчёт сравнения сканов и рендера main.pdf (index.html + изображения)
├── debug_preproc/            # Отладочные артефакты предобработки
└── debug_lines/              # Отладочные артефакты сегментации строк
```

---

## 4. Стек и ключевые пакеты
* **Язык и сборка:** Java 21, Maven (`pom.xml`), JUnit 5 (`OcrPipelineTest`).
* **CLI:** `picocli` (`org.scan2tex.cli`: `InitCommand`, `OcrCommand`, `BuildTexCommand` и др.).
* **Обработка изображений и PDF:** Apache PDFBox, OpenCV (`nu.pattern.OpenCV`, `org.scan2tex.core.ingest`).
* **OCR и PAGE XML:** Tess4J / Tesseract 5 (`org.scan2tex.core.ocr.TesseractOcrEngine`), PRImA PAGE XML (`org.scan2tex.core.pagexml`).
* **Типографика и экспорт:** LuaLaTeX (`fontspec`, `polyglossia`, `microtype`, `geometry`, `float`, `tikz`, `eso-pic`).

---

## 5. Следующие шаги (Backlog)
1. Прогнать полный набор модульных тестов (`mvn test`) и зафиксировать состояние в репозитории `scan2tex-gemeni`.
2. При необходимости дальнейшего развития:
   * Добавить unit-тесты для `LuaLaTeXGenerator` (режимы `BOOK` и `LAYOUT`, генерация обложки, склейка переносов) и `PatchApplier` (проверка fallback по `IoU >= 0.5`).
   * Уточнить условие повторного прохода в `BuildTexCommand.runLuaLaTeX` (проверка конкретных предупреждений LaTeX вроде `Rerun to get cross-references right` вместо общего поиска подстроки `rerun`).
   * Доработать полировку книжной вёрстки (колонтитулы, нумерация страниц, распознавание сносок и эпиграфов).
   * **Автоматическое определение выравнивания (и трекинга) на скане:** патчи (`patches/page_XXXX.json`) — это исключительный инструмент для ручной точечной коррекции; программа должна автоматически определять стиль выравнивания (`LEFT`, `CENTER`, `RIGHT`, `JUSTIFY`, область `PAGE`/`REGION`) по геометрии строк/регионов на скане (на этапе OCR/анализа макета в `02_pagexml_raw`) и воспроизводить его в `.tex`-файлах без необходимости писать патчи.
