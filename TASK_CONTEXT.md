# Технический брифинг (Handoff): проект `scan2tex`

## 1. Главная цель
Построить на Java 21 (Maven) CLI-конвейер для реконструкции отсканированных книг из PDF в **LuaLaTeX** через промежуточный формат **PRImA PAGE XML**, обеспечивающий физическое выпрямление «пляшущих» символов/строк на растре и сохранение оригинальной вёрстки (включая иллюстрации и цветные факсимиле).

## 2. Принятые архитектурные решения и ограничения
* **Стек**:
  * Java 21, Maven (`maven-shade-plugin` с `ServicesResourceTransformer` для объединения SPI-дескрипторов ImageIO).
  * `picocli 4.7.6` (CLI-интерфейс).
  * `Apache PDFBox 3.0.3` + `jbig2-imageio 3.0.4` + `jai-imageio-core 1.4.0` + `jai-imageio-jpeg2000 1.4.0`.
  * `OpenCV 4.9.0-0` (`org.openpnp`), `Tess4J 5.13.0`, `Jackson XML/Databind 2.18.2`.
* **Структура рабочей директории книги** (например, `work/pages/`):
  * `book-config.json`, `patches.json`
  * `01_images/` — извлечённые страницы `page_XXXX.png` (нормализованы к ~300 DPI, `1535x2362 px`).
  * `01_preprocessed/` — очищенные слои для OCR (`page_XXXX_clean.png`) и вырезанные иллюстрации/акценты (`page_XXXX_img_YY.png`).
  * `debug_preproc/` — уменьшенные контрольные оверлеи (`debug_XXXX.jpg`) с сеткой и рамками регионов.
  * `02_pagexml_raw/`, `03_pagexml_patched/`, `04_tex_project/` (`assets/`, `pages/`).
* **Специфика входных данных (`sample.pdf`, 570 стр.)**:
  * **Стр. 1**: цветная обложка с рукописным названием (сохраняется целиком как `ImageRegion`).
  * **Стр. 2, 8 и др.**: пустые листы-разделители (`BLANK`, отсекаются по `inkRatio < 0.0005`).
  * **Стр. 4, 5**: титульные листы с красным рукописным факсимиле авторов, хвостик буквы «р» которого пересекает чёрный заголовок «СОБРАНИЕ СОЧИНЕНИЙ» (выделяются попиксельно по HSV-маске `S > 60`, со слоя OCR стираются только цветные пиксели).
  * **Стр. 7**: полутоновый портрет (`JPEG 2000`) с печатной подписью снизу.
  * **Стр. 3, 6, 9–569**: бинарные сканы 1 bpc (`JBIG2`) с лёгким наклоном и искривлением базовых линий высокой печати.
* **Единый CLI-интерфейс**: во всех командах используется общий `@Mixin PageRangeOption` (`-p / --pages`, формат `1,2,3,7` или `1-10,50-`) для пошаговой визуальной отладки.

## 3. Схема конфигурации (`book-config.json`)
Файл создаётся командой `init` в корне рабочей директории книги (`work/<book-id>/book-config.json`) и хранит параметры источника, целевой вёрстки и этапов конвейера:

```json
{
  "bookId": "pages",
  "title": "Книга: pages",
  "sourcePdf": "/path/to/sample.pdf",
  "totalPages": 570,
  "targetDpi": 300,
  "language": "rus",
  "layoutProfile": {
    "id": "fiction-60x90-16",
    "description": "Стандартная книжная вёрстка 60x90/16 (145x215 мм)",
    "paperWidthMm": 145.0,
    "paperHeightMm": 215.0,
    "marginsMm": {
      "top": 18.0,
      "bottom": 20.0,
      "inner": 16.0,
      "outer": 22.0
    },
    "baseFontSizePt": 10.5,
    "leadingPt": 13.0
  },
  "directories": {
    "images": "01_images",
    "preprocessed": "01_preprocessed",
    "straightened": "01_straightened",
    "pageXmlRaw": "02_pagexml_raw",
    "pageXmlPatched": "03_pagexml_patched",
    "texProject": "04_tex_project"
  }
}
```
*Примечание для агента*: при реализации новых подкоманд (`preprocess`, `straighten`, `ocr`, `build-tex`) рекомендуется поддерживать передачу `--work-dir <dir>` с чтением путей и параметров (`targetDpi`, `language`, `layoutProfile`) напрямую из `book-config.json`.

## 4. Что уже реализовано
* `pom.xml` — настроен со всеми зависимостями и `ServicesResourceTransformer` (декодирование JBIG2 и JPEG 2000 полностью работает).
* `src/main/java/org/scan2tex/cli/Scan2TexCli.java` — корневой CLI с подкомандами `init`, `ingest`, `preprocess`.
* `src/main/java/org/scan2tex/cli/PageRangeOption.java` — общий парсер диапазонов страниц.
* `src/main/java/org/scan2tex/cli/PreprocessCommand.java` — CLI-команда предобработки (`-i`, `-o`, `-d`, `--pages`).
* `src/main/java/org/scan2tex/preprocess/PagePreprocessor.java` и `ImageSegmenterUtils.java` — классификация страниц (`BLANK`, `BINARY_TEXT`, `GRAYSCALE_OR_PHOTO`), попиксельное извлечение цветных акцентов (HSV), очистка шума, глобальный `deskew`, сегментация `ImageRegion`/`TextRegion` и генерация `debug_XXXX.jpg`.

## 5. На чём остановились и что осталось сделать
1. **Финальная калибровка `PagePreprocessor` / `ImageSegmenterUtils` (3 точечные правки, готовы к применению)**:
   * Отфильтровать цветную маску в `PagePreprocessor` через `removeSmallNoise(rawColorMask, 25)` (чтобы цветная пыль внизу стр. 4 не растягивала красную рамку до низа страницы).
   * Снизить порог отделения фото от фона в `processIllustrationPage` с `240` до `215` (чтобы печатная подпись под портретом на стр. 7 отделялась в `TextRegion`, а не вклеивалась в фото).
   * Увеличить морфологическое ядро в `ImageSegmenterUtils.segmentRegions` с `Size(25, 10)` до `Size(40, 14)` (чтобы строки абзацев на 300 DPI не дробились на отдельные слова).
2. **Следующий модуль — `LineStraightener` + CLI-команда `straighten` (не начато)**:
   * Найти текстовые строки на `page_XXXX_clean.png`, построить базовую линию каждой строки (полином 2-й степени по нижним точкам глифов с отсечением нижних выносных элементов `р, у, ф, д`), физически выровнять колонки пикселей по вертикали, сохранить в `01_straightened/` и сгенерировать отладочный оверлей `debug_lines/lines_XXXX.jpg` (красная кривая до правки / синяя прямая после).
3. **Модуль OCR и экспорта в PRImA PAGE XML (`02_pagexml_raw`)**:
   * Распознавание через `Tess4J` по выпрямленным страницам с сохранением иерархии `ImageRegion` (из шага предобработки) и `TextRegion -> TextLine -> Word -> Glyph` с координатами базовых линий.
4. **Применение патчей (`03_pagexml_patched`) и генерация LuaLaTeX (`04_tex_project`)**:
   * Сборка `.tex`-файлов страниц и главного документа с подключением вырезанных ассетов и компиляцией через `lualatex`.
