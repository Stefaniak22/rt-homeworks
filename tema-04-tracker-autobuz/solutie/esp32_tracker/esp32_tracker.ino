#include <WiFi.h>
#include <PubSubClient.h>
#include <ArduinoJson.h>
#include "freertos/FreeRTOS.h"
#include "freertos/task.h"
#include "freertos/queue.h"
#include "freertos/semphr.h"

// --- Configuratie retea si broker ---
const char* WIFI_SSID     = "";
const char* WIFI_PASSWORD = "";

const char* MQTT_BROKER   = "control.aut.utcluj.ro";
const int   MQTT_PORT     = 11188;
const char* MQTT_USER     = ""; // completeaza daca cere brokerul
const char* MQTT_PASS     = "";

const char* TOPIC_STATUS  = "ssatr/kadar-stefania/devices/esp32-tracker/status";
const char* TOPIC_BOARDED = "ssatr/kadar-stefania/devices/esp32-tracker/boarded";

// --- Pini ESP32-C3 Super Mini ---
constexpr int LED_PIN      = 8; // LED onboard (de regula active LOW pe C3 Super Mini)
constexpr bool LED_ACTIVE_LOW = true;

// --- Stari primite de la aplicatia Java ---
enum BusState {
  STATE_IDLE = 0,
  STATE_FAR,
  STATE_NEAR,
  STATE_ARRIVING
};

struct TrackerState {
  BusState state = STATE_IDLE;
  long distanceM = -1;
  long etaSec = -1;
  char line[32] = "";
  char stop[64] = "";
};

TrackerState gState;
SemaphoreHandle_t gStateMutex;
SemaphoreHandle_t gBootSem;
QueueHandle_t gBoardedQueue;

WiFiClient espClient;
PubSubClient mqttClient(espClient);

volatile unsigned long lastIsrMillis = 0;

void IRAM_ATTR onBootButtonISR() {
  unsigned long now = millis();
  if (now - lastIsrMillis > 250) { // debounce simplu in ISR
    lastIsrMillis = now;
    BaseType_t xHigherPriorityTaskWoken = pdFALSE;
    xSemaphoreGiveFromISR(gBootSem, &xHigherPriorityTaskWoken);
    portYIELD_FROM_ISR(xHigherPriorityTaskWoken);
  }
}

void setLed(bool on) {
  if (LED_ACTIVE_LOW) {
    digitalWrite(LED_PIN, on ? LOW : HIGH);
  } else {
    digitalWrite(LED_PIN, on ? HIGH : LOW);
  }
}

void handleMqttMessage(char* topic, byte* payload, unsigned int length) {
  String msg;
  msg.reserve(length + 1);
  for (unsigned int i = 0; i < length; i++) {
    msg += (char)payload[i];
  }

  StaticJsonDocument<384> doc;
  if (deserializeJson(doc, msg) != DeserializationError::Ok) {
    Serial.println("[MQTT] JSON invalid primit");
    return;
  }

  xSemaphoreTake(gStateMutex, portMAX_DELAY);

  const char* st = doc["status"] | "IDLE";
  if (strcmp(st, "ARRIVING") == 0) {
    gState.state = STATE_ARRIVING;
  } else if (strcmp(st, "NEAR") == 0) {
    gState.state = STATE_NEAR;
  } else if (strcmp(st, "FAR") == 0) {
    gState.state = STATE_FAR;
  } else {
    gState.state = STATE_IDLE;
  }

  gState.distanceM = doc["distance_m"] | -1;
  gState.etaSec = doc["eta_sec"] | -1;
  strlcpy(gState.line, doc["line"] | "", sizeof(gState.line));
  strlcpy(gState.stop, doc["stop"] | "", sizeof(gState.stop));

  xSemaphoreGive(gStateMutex);

  Serial.printf("[MQTT] Status=%s dist=%ldm eta=%lds\n", st, gState.distanceM, gState.etaSec);
}

void ensureWifiAndMqtt() {
  if (WiFi.status() != WL_CONNECTED) {
    WiFi.mode(WIFI_STA);
    WiFi.begin(WIFI_SSID, WIFI_PASSWORD);
    Serial.print("[WiFi] Conectare");
    while (WiFi.status() != WL_CONNECTED) {
      vTaskDelay(pdMS_TO_TICKS(500));
      Serial.print(".");
    }
    Serial.printf("\n[WiFi] Conectat, IP: %s\n", WiFi.localIP().toString().c_str());
  }

  while (!mqttClient.connected()) {
    String clientId = "esp32-tracker-" + String((uint32_t)ESP.getEfuseMac(), HEX);
    bool ok = (strlen(MQTT_USER) > 0)
      ? mqttClient.connect(clientId.c_str(), MQTT_USER, MQTT_PASS)
      : mqttClient.connect(clientId.c_str());

    if (ok) {
      Serial.println("[MQTT] Conectat la broker");
      mqttClient.subscribe(TOPIC_STATUS);
    } else {
      Serial.printf("[MQTT] Eroare conectare rc=%d, reincerc...\n", mqttClient.state());
      vTaskDelay(pdMS_TO_TICKS(2000));
    }
  }
}

// Task 1: Comunicare Wi-Fi & MQTT (primeste status, trimite confirmarea de urcare)
void taskMqttComm(void* pvParameters) {
  (void)pvParameters;
  mqttClient.setServer(MQTT_BROKER, MQTT_PORT);
  mqttClient.setCallback(handleMqttMessage);

  for (;;) {
    ensureWifiAndMqtt();
    mqttClient.loop();

    uint8_t boardedFlag = 0;
    while (xQueueReceive(gBoardedQueue, &boardedFlag, 0) == pdTRUE) {
      xSemaphoreTake(gStateMutex, portMAX_DELAY);
      StaticJsonDocument<256> outDoc;
      outDoc["event"] = "BOARDED";
      outDoc["line"] = gState.line;
      outDoc["stop"] = gState.stop;
      outDoc["distance_m"] = gState.distanceM;
      outDoc["timestamp_ms"] = millis();

      // Dupa confirmarea urcarii, trecem local in IDLE pana la urmatorul update
      gState.state = STATE_IDLE;
      xSemaphoreGive(gStateMutex);

      char buffer[256];
      size_t n = serializeJson(outDoc, buffer);
      bool published = mqttClient.publish(TOPIC_BOARDED, buffer, n);
      Serial.printf("[MQTT] Publicat BOARDED (%s): %s\n", published ? "OK" : "FAIL", buffer);
    }

    vTaskDelay(pdMS_TO_TICKS(50));
  }
}

// Task 2: Control LED in functie de cat de aproape este autobuzul
void taskLedControl(void* pvParameters) {
  (void)pvParameters;
  for (;;) {
    xSemaphoreTake(gStateMutex, portMAX_DELAY);
    BusState currentState = gState.state;
    xSemaphoreGive(gStateMutex);

    switch (currentState) {
      case STATE_ARRIVING:
        // Foarte aproape / in statie: clipire rapida
        setLed(true);
        vTaskDelay(pdMS_TO_TICKS(120));
        setLed(false);
        vTaskDelay(pdMS_TO_TICKS(120));
        break;

      case STATE_NEAR:
        // Se apropie: clipire moderata
        setLed(true);
        vTaskDelay(pdMS_TO_TICKS(450));
        setLed(false);
        vTaskDelay(pdMS_TO_TICKS(450));
        break;

      case STATE_FAR:
        // Departat: puls scurt la fiecare 2 secunde
        setLed(true);
        vTaskDelay(pdMS_TO_TICKS(80));
        setLed(false);
        vTaskDelay(pdMS_TO_TICKS(1920));
        break;

      case STATE_IDLE:
      default:
        // Fara urmarire activa: stins
        setLed(false);
        vTaskDelay(pdMS_TO_TICKS(250));
        break;
    }
  }
}

// Task 3: Tratare eveniment buton BOOT declansat prin intrerupere
void taskButtonHandler(void* pvParameters) {
  (void)pvParameters;
  for (;;) {
    if (xSemaphoreTake(gBootSem, portMAX_DELAY) == pdTRUE) {
      Serial.println("[BOOT] Buton apasat -> confirmare urcare");
      uint8_t ev = 1;
      xQueueSend(gBoardedQueue, &ev, pdMS_TO_TICKS(100));
    }
  }
}

void setup() {
  Serial.begin(115200);
  delay(300);

  pinMode(LED_PIN, OUTPUT);
  setLed(false);

  pinMode(BOOT_PIN, INPUT_PULLUP);

  gStateMutex = xSemaphoreCreateMutex();
  gBootSem = xSemaphoreCreateBinary();
  gBoardedQueue = xQueueCreate(5, sizeof(uint8_t));

  attachInterrupt(digitalPinToInterrupt(BOOT_PIN), onBootButtonISR, FALLING);

  xTaskCreate(taskMqttComm, "taskMqttComm", 4096, nullptr, 2, nullptr);
  xTaskCreate(taskLedControl, "taskLedControl", 2048, nullptr, 1, nullptr);
  xTaskCreate(taskButtonHandler, "taskButtonHandler", 3072, nullptr, 2, nullptr);
}

void loop() {
  // Totul ruleaza in taskuri FreeRTOS
  vTaskDelay(pdMS_TO_TICKS(1000));
}