mvn clean package

JAR="target/scan2tex-0.1.0-SNAPSHOT.jar"

java -jar "$JAR" init -w work/pages -i work/samples/book-vol1.pdf -p fiction-60x90-16

java -jar "$JAR" ingest -w work/pages --pages 1-10

java -jar "$JAR" preprocess -i work/pages/01_images -o work/pages/01_preprocessed -d work/pages/debug_preproc -p 1-10

java -jar "$JAR" straighten --work-dir work/pages -p 1-10

java -jar "$JAR" ocr --work-dir work/pages -p 1-10

java -jar "$JAR" patch -w work/pages -p 1-10

java -jar "$JAR" build-tex -w work/pages -p 1-10

# Максимально близко к скану (по умолчанию)
#java -jar target/scan2tex-0.1.0-SNAPSHOT.jar build-tex -w work/pages --layout-mode layout --compile

# Аккуратная современная книга
#java -jar target/scan2tex-0.1.0-SNAPSHOT.jar build-tex -w work/pages --layout-mode book --compile
