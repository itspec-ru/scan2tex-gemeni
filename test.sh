mvn clean package

java -jar target/scan2tex-0.1.0-SNAPSHOT.jar init -w work/pages -i work/samples/book-vol1.pdf -p fiction-60x90-16

java -jar target/scan2tex-0.1.0-SNAPSHOT.jar ingest -w work/pages --pages 1-10

java -jar target/scan2tex-0.1.0-SNAPSHOT.jar preprocess -i work/pages/01_images -o work/pages/01_preprocessed -d work/pages/debug_preproc -p 1-10

java -jar target/scan2tex-0.1.0-SNAPSHOT.jar straighten --work-dir work/pages -p 1-10

java -jar target/scan2tex-0.1.0-SNAPSHOT.jar ocr --work-dir work/pages -p 1-10
