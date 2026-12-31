JAR=target/scan2tex-0.1.0-SNAPSHOT.jar
WORK=work/mybook
SRC=work/source/book-vol1.pdf


mvn -DskipTests package

# 1. Инициализация
java -jar $JAR init -w $WORK -i $SRC -p fiction-60x90-16 -l rus

# 2. Извлечение страниц (PDF → 01_images/page_XXXX.png, deskew, 300 DPI)
java -jar $JAR ingest -w $WORK  -p 1-10

# 3. Предобработка (классификация, цвет, сегментация, debug_preproc/)
java -jar $JAR preprocess -w $WORK -p 1-10

# 4. Выпрямление базовых линий (01_straightened/, debug_lines/)
java -jar $JAR straighten -w $WORK -p 1-10

# 5. OCR → 02_pagexml_raw/
java -jar $JAR ocr -w $WORK --tessdata /usr/share/tessdata -p 1-10

# 6. Патчи → 03_pagexml_patched/
java -jar $JAR patch -w $WORK -p 1-10

# 7. Генерация LuaLaTeX (и опционально компиляция)
java -jar $JAR build-tex -w $WORK --layout-mode LAYOUT --compile -p 1-10
# или
#java -jar $JAR build-tex -w $WORK --layout-mode BOOK --compile

java -jar $JAR compare -w $WORK --scans-dir $WORK/01_images --pages 1-10 --dpi 200
