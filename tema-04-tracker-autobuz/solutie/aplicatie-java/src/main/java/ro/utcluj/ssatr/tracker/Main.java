package ro.utcluj.ssatr.tracker;

import java.util.List;
import java.util.Scanner;

public class Main {
    public static void main(String[] args) throws Exception {
        CtpApiClient api = new CtpApiClient();
        List<CtpApiClient.LineInfo> lines = api.fetchLines();
        if (lines.isEmpty()) {
            System.out.println("Nu s-au gasit linii.");
            return;
        }

        System.out.println("=== LINII DISPONIBILE ===");
        for (int i = 0; i < lines.size(); i++) {
            CtpApiClient.LineInfo l = lines.get(i);
            System.out.printf("%d. Linia %s (route_id=%d) - %s [%s]%n",
                    i, l.line(), l.routeId(), l.name(), l.type());
        }

        Scanner sc = new Scanner(System.in);
        System.out.print("Alege indexul liniei: ");
        int lineIdx = Integer.parseInt(sc.nextLine().trim());
        CtpApiClient.LineInfo chosenLine = lines.get(lineIdx);

        List<CtpApiClient.StopInfo> stops = api.fetchStops(chosenLine.routeId());
        if (stops.isEmpty()) {
            System.out.println("Nu s-au gasit statii pentru linia selectata.");
            return;
        }

        System.out.println("=== STATII PE LINIA " + chosenLine.line() + " ===");
        for (int i = 0; i < stops.size(); i++) {
            CtpApiClient.StopInfo s = stops.get(i);
            System.out.printf("%d. %s (sens: %s)%n", i, s.name(), s.headsign());
        }

        System.out.print("Alege indexul statiei: ");
        int stopIdx = Integer.parseInt(sc.nextLine().trim());
        CtpApiClient.StopInfo chosenStop = stops.get(stopIdx);

        MqttConnection mqtt = new MqttConnection("bus-tracker");
        mqtt.connect();

        VehicleTrackerService service = new VehicleTrackerService(chosenLine, chosenStop, mqtt);
        service.start();

        System.out.println("Tracker activ. Apasa ENTER pentru a iesi...");
        sc.nextLine();

        service.close();
        mqtt.disconnect();
    }
}