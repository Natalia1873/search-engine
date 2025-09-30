## 🔎 Search Engine
Локальный поисковый движок для индексации и поиска по веб-сайтам. Учебный проект на Java (Spring Boot) с поддержкой морфологического анализа текста.

## 📋 Требования

- JDK 17+
- Maven 3.6+
- MySQL 8.0+


## 🚀 Возможности

- Многопоточный обход сайтов с использованием ForkJoinPool
- Полная индексация всех сайтов из конфигурации
- Остановка индексации в любой момент
- Индексация/обновление отдельной страницы
- Морфологический анализ текста (лемматизация) для русского языка
- Поиск по ключевым словам с учетом морфологии
- Расчет релевантности результатов
- Подсветка совпадений в сниппетах
- Статистика по проиндексированным сайтам
- REST API и веб-интерфейс


## 🛠️ Технологии

- Java 17
- Spring Boot 2.7.1
- Spring Data JPA / Hibernate
- MySQL 8
- Jsoup 1.15.3 (парсинг HTML)
- Lucene Morphology 1.5 (лемматизация)
- Thymeleaf (шаблонизатор)
- Lombok
- Maven


## 📂 Структура проекта
```SearchEngine/
├── src/
│   ├── main/
│   │   ├── java/searchengine/
│   │   │   ├── config/          # Конфигурационные классы
│   │   │   ├── controllers/     # REST контроллеры
│   │   │   ├── dto/             # Data Transfer Objects
│   │   │   ├── model/           # JPA сущности
│   │   │   ├── repository/      # Репозитории для работы с БД
│   │   │   └── services/        # Бизнес-логика
│   │   └── resources/
│   │       ├── static/          # Статические ресурсы (CSS, JS)
│   │       └── templates/       # HTML шаблоны
├── pom.xml
├── application.yaml             # Конфигурация приложения
└── README.md
```

## 🔧 Настройка перед запуском
### 1. Настройка Maven для Lucene Morphology

Создайте или отредактируйте файл `~/.m2/settings.xml:`

**Windows**: `C:\Users\<Имя пользователя>\.m2\settings.xml`

**Linux/Mac**: `/home/<Имя пользователя>/.m2/settings.xml`


```
<settings xmlns="http://maven.apache.org/SETTINGS/1.0.0"
          xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance"
          xsi:schemaLocation="http://maven.apache.org/SETTINGS/1.0.0
          https://maven.apache.org/xsd/settings-1.0.0.xsd">
  <servers>
    <server>
      <id>skillbox-gitlab</id>
      <configuration>
        <httpHeaders>
          <property>
            <name>Private-Token</name>
            <value>wtb5axJDFX9Vm_W1Lexg</value>
          </property>
        </httpHeaders>
      </configuration>
    </server>
  </servers>
</settings>
```
### 3. Создание базы данных
```sql
CREATE DATABASE search_engine CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci;
```

### 4. Конфигурация приложения

Создайте файл `application.yaml` в корне проекта:

```yaml
server:
  port: 8080

spring:
  datasource:
    url: jdbc:mysql://localhost:3306/search_engine?useSSL=false&requireSSL=false&allowPublicKeyRetrieval=true
    username: root
    password: your_password
    driver-class-name: com.mysql.cj.jdbc.Driver
  jpa:
    hibernate:
      ddl-auto: update
    show-sql: false
    properties:
      hibernate:
        dialect: org.hibernate.dialect.MySQL8Dialect

indexing-settings:
  sites:
    - url: https://www.playback.ru
      name: PlayBack.Ru
    - url: http://radiomv.ru/
      name: RadioMv.Ru
    - url: https://dombulgakova.ru/
      name: DomBulgakova.Ru

crawler:
  user-agent: "SearchBot/1.0"
  referrer: "http://www.google.com"
  delay-ms: 1000

search:
  max-lemma-percent: 0.8
```


## ▶️ Запуск проекта

1. **Клонировать репозиторий:**
```bash
   git clone <url-вашего-репозитория>
   cd SearchEngine
```

2. **Настроить Maven** (см. раздел выше)
3. **Создать базу данных** `search_engine`
4. **Настроить** `application.yaml` (указать пароль БД)
5. **Собрать и запустить:**

```bash
   mvn clean install
   mvn spring-boot:run
```

6. **Открыть в браузере:** http://localhost:8080


## 🌐 Веб-интерфейс

После запуска доступны три вкладки:

-**Dashboard** — общая и детальная статистика по сайтам

-**Management** — управление индексацией (запуск/остановка/добавление страницы)

-**Search** — тестирование поиска


## 🧠 Принцип работы

1.Приложение обходит все страницы указанных сайтов

2.Извлекает текст из HTML (без тегов)

3.Разбивает текст на слова и преобразует в леммы (начальные формы)

4.Исключает служебные части речи (предлоги, союзы, частицы, междометия)

5.Сохраняет леммы и их частоту в базу данных

6.При поиске:

-Преобразует запрос в леммы

-Находит страницы, содержащие все леммы

-Рассчитывает релевантность каждой страницы

-Сортирует по убыванию релевантности

-Формирует сниппеты с подсветкой совпадений


## 📝 Лицензия
Учебный проект

## 👩‍💻 Автор
Natalia1873
