FROM ghcr.io/cirruslabs/flutter:3.38.9

WORKDIR /app
COPY pubspec.yaml ./
RUN flutter pub get
COPY . .

CMD ["flutter", "test"]
