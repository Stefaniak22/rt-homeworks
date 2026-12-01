# Tema 04 – Tracker personal de autobuz pe ESP32-C3

## Arhitectură
- **CTP Cluj live (REST + RabbitMQ):** Furnizează lista liniilor și stațiilor prin API-ul REST și pozițiile vehiculelor în timp real pe exchange-ul fanout `cluj.vehicles` (`control.aut.utcluj.ro:11156`).
- **Aplicația Java (`aplicatie-java`):** Permite selectarea liniei și a stației, creează o coadă proprie legată de `cluj.vehicles`, calculează distanța și ETA-ul față de stație, publică starea pe MQTT și ascultă confirmarea de urcare.
- **Broker MQTT (`control.aut.utcluj.ro:11188`):** Realizează schimbul de mesaje între aplicația Java și dispozitivul ESP32-C3.
- **ESP32-C3 Super Mini (`esp32_tracker`):** Primește starea autobuzului, semnalizează proximitatea prin LED-ul onboard (`GPIO8`) și trimite confirmarea de urcare la apăsarea butonului `BOOT` (`GPIO9`).

```mermaid
flowchart LR
    L["CTP Cluj live (REST + RabbitMQ)"] -- "cluj.vehicles (fanout)" --> R(("RabbitMQ :11156"))
    R -- "coada proprie" --> J["Aplicatia Java"]
    L -- "API REST linii / statii" --> J
    J <--> B(("Broker MQTT :11188"))
    B <--> E["ESP32-C3 Super Mini"]