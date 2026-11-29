# WebFlux Filters / WebFlux 필터

[ENG](#eng) | [KR](#kr)

## ENG

### Project structure

```text
pom.xml
src/main/java/io/github/parkwoong/gateway/Application.java
src/main/java/io/github/parkwoong/gateway/filter/HistoryLogger.java
src/main/java/io/github/parkwoong/gateway/filter/TransactionIdFilter.java
src/main/java/io/github/parkwoong/gateway/handler/SampleHandler.java
src/main/java/io/github/parkwoong/gateway/history/History.java
src/main/java/io/github/parkwoong/gateway/history/HistoryIdClass.java
src/main/java/io/github/parkwoong/gateway/history/HistoryRepository.java
src/main/java/io/github/parkwoong/gateway/properties/FilterProperties.java
src/main/java/io/github/parkwoong/gateway/util/TransactionIdGenerator.java
src/main/resources/application.properties
src/test/java/io/github/parkwoong/gateway/TransactionIdFilterTest.java
```

### Code explanation

TransactionIdFilter keeps the `transaction_id` request header or generates one when absent, then stores
it in the exchange. HistoryLogger reads and replays the request
body, wraps the response, and stores request metadata in H2. The sample handler returns the POST
body. Stored headers and bodies are redacted.

### Run and test

Use JDK 8 and Maven 3.6.3+.

```sh
java -version
mvn clean verify
mvn spring-boot:run
```

POST text to /sample. TransactionIdFilterTest checks transaction ID generation and propagation. The application listens on
localhost:8080.

#### Postman API

##### Echo through the filters

**Request**

- Method: POST
- URL: http://localhost:8080/sample
- Content-Type: text/plain
- transaction_id: client-123 (optional; generated if absent)

~~~text
hello
~~~

**Response**

- Status: 200 OK

~~~text
hello
~~~

## KR

### 프로젝트 구조

```text
pom.xml
src/main/java/io/github/parkwoong/gateway/Application.java
src/main/java/io/github/parkwoong/gateway/filter/HistoryLogger.java
src/main/java/io/github/parkwoong/gateway/filter/TransactionIdFilter.java
src/main/java/io/github/parkwoong/gateway/handler/SampleHandler.java
src/main/java/io/github/parkwoong/gateway/history/History.java
src/main/java/io/github/parkwoong/gateway/history/HistoryIdClass.java
src/main/java/io/github/parkwoong/gateway/history/HistoryRepository.java
src/main/java/io/github/parkwoong/gateway/properties/FilterProperties.java
src/main/java/io/github/parkwoong/gateway/util/TransactionIdGenerator.java
src/main/resources/application.properties
src/test/java/io/github/parkwoong/gateway/TransactionIdFilterTest.java
```

### 코드 설명

TransactionIdFilter가 `transaction_id` 요청 헤더를 유지하거나 없으면 생성하여 exchange에 넣는다. HistoryLogger가 요청 본문을 읽고 다시
전달하며 응답을 감싼 뒤 요청 메타데이터를 H2에 저장한다. 샘플 핸들러는 POST 본문을 반환한다. 저장되는 헤더와
본문은 가린다.

### 실행과 테스트

JDK 8, Maven 3.6.3 이상 사용. 저장소 루트에서 실행.

```sh
java -version
mvn clean verify
mvn spring-boot:run
```

/sample에 텍스트를 POST. TransactionIdFilterTest는 거래 ID 생성과 전달을 확인한다. 앱은 localhost:8080에서
실행된다.

#### Postman API

##### 필터를 거쳐 본문 반환

**요청**

- 메서드: POST
- URL: http://localhost:8080/sample
- Content-Type: text/plain
- transaction_id: client-123 (선택; 없으면 생성)

~~~text
hello
~~~

**응답**

- 상태: 200 OK

~~~text
hello
~~~
