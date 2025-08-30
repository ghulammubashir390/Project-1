package application;

import javafx.animation.AnimationTimer;
import javafx.application.Application;
import javafx.geometry.Insets;
import javafx.geometry.Point2D;
import javafx.scene.Scene;
import javafx.scene.canvas.Canvas;
import javafx.scene.canvas.GraphicsContext;
import javafx.scene.control.*;
import javafx.scene.input.MouseButton;
import javafx.scene.layout.*;
import javafx.scene.paint.Color;
import javafx.stage.Stage;

import java.io.*;
import java.text.DecimalFormat;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Smart City Traffic Management System Simulation
 * Single-file JavaFX application illustrating:
 * - City modeled as a graph (intersections = nodes, roads = edges)
 * - Vehicles moving in discrete time steps
 * - Traffic lights at intersections with adaptive timing
 * - Pathfinding using Dijkstra (re-route when congestion)
 * - Congestion management & priority queue to handle overloaded roads
 * - Emergency vehicles with priority
 * - Weather/time-of-day effects on speed
 * - Vehicle-to-infrastructure communication (simple messaging)
 * - Basic reporting and save/load of map
 *
 * To run: create Java project with JavaFX set up, put this file under package 'application'.
 */
public class SmartCityTrafficSimulation extends Application {

    // Canvas drawing
    private static final int CANVAS_W = 1000;
    private static final int CANVAS_H = 700;

    // Simulation state
    private CityGraph city;
    private Map<Integer, Vehicle> vehicles = new HashMap<>();
    private AtomicInteger vehicleCounter = new AtomicInteger(1);
    private boolean running = false;
    private double timeStepSeconds = 0.5; // each tick ~ half second

    // Simulation parameters
    private double baseSpeed = 60.0; // km/h mapped to px/s scale
    private double weatherSpeedFactor = 1.0;
    private boolean raining = false;
    private boolean night = false;

    // UI
    private Canvas canvas;
    private Label statusLabel = new Label("Ready");
    private DecimalFormat df = new DecimalFormat("0.00");

    // Congestion management
    private PriorityQueue<Road> congestionQueue;
    private int congestionThreshold = 6; // vehicles on a road before considered congested

    // Reports
    private List<String> reportLines = new ArrayList<>();

    @Override
    public void start(Stage primaryStage) {
        city = CityGraph.sampleGraph(); // create a demo graph
        congestionQueue = new PriorityQueue<>((r1, r2) -> Integer.compare(r2.getLoad(), r1.getLoad()));

        BorderPane root = new BorderPane();
        canvas = new Canvas(CANVAS_W, CANVAS_H);
        canvas.setOnMouseClicked(e -> {
            if (e.getButton() == MouseButton.PRIMARY) {
                // add a passenger vehicle from nearest node to a random node
                Node nearest = city.findNearestNode(e.getX(), e.getY());
                if (nearest != null) spawnRandomVehicleAt(nearest, false);
            } else if (e.getButton() == MouseButton.SECONDARY) {
                Node nearest = city.findNearestNode(e.getX(), e.getY());
                if (nearest != null) spawnRandomVehicleAt(nearest, true); // emergency
            }
        });

        VBox controls = buildControls();
        root.setRight(controls);
        root.setCenter(canvas);
        root.setBottom(statusLabel);
        BorderPane.setMargin(controls, new Insets(10));

        Scene scene = new Scene(root);
        primaryStage.setScene(scene);
        primaryStage.setTitle("Smart City Traffic Management Simulation");
        primaryStage.show();

        AnimationTimer timer = new AnimationTimer() {
            long last = 0;

            @Override
            public void handle(long now) {
                if (last == 0) last = now;
                double elapsed = (now - last) / 1e9; // seconds
                if (running && elapsed >= timeStepSeconds) {
                    stepSimulation();
                    last = now;
                }
                draw();
            }
        };
        timer.start();
    }

    private VBox buildControls() {
        VBox box = new VBox(10);
        box.setPadding(new Insets(10));

        Button startBtn = new Button("Start");
        Button pauseBtn = new Button("Pause");
        Button stepBtn = new Button("Step");
        Button spawnBtn = new Button("Spawn Vehicle");
        Button spawnEmergency = new Button("Spawn Emergency");
        Button saveBtn = new Button("Save Map");
        Button loadBtn = new Button("Load Map");
        Button reportBtn = new Button("Generate Report");

        startBtn.setOnAction(e -> { running = true; statusLabel.setText("Running"); });
        pauseBtn.setOnAction(e -> { running = false; statusLabel.setText("Paused"); });
        stepBtn.setOnAction(e -> { stepSimulation(); draw(); statusLabel.setText("Stepped"); });

        spawnBtn.setOnAction(e -> {
            Node a = city.randomNode();
            spawnRandomVehicleAt(a, false);
        });
        spawnEmergency.setOnAction(e -> {
            Node a = city.randomNode();
            spawnRandomVehicleAt(a, true);
        });

        CheckBox rainCB = new CheckBox("Raining");
        CheckBox nightCB = new CheckBox("Night");
        Slider speedSlider = new Slider(0.5, 2.0, 1.0);
        speedSlider.setShowTickLabels(true);
        speedSlider.setShowTickMarks(true);

        rainCB.setOnAction(e -> {
            raining = rainCB.isSelected();
            weatherSpeedFactor = raining ? 0.7 : 1.0;
        });
        nightCB.setOnAction(e -> night = nightCB.isSelected());
        speedSlider.valueProperty().addListener((obs, oldV, newV) -> baseSpeed = 60 * newV.doubleValue());

        saveBtn.setOnAction(e -> {
            try { city.saveToFile("city_map.txt"); statusLabel.setText("Map saved"); }
            catch (Exception ex) { statusLabel.setText("Save failed: " + ex.getMessage()); }
        });
        loadBtn.setOnAction(e -> {
            try { city = CityGraph.loadFromFile("city_map.txt"); statusLabel.setText("Map loaded"); }
            catch (Exception ex) { statusLabel.setText("Load failed: " + ex.getMessage()); }
        });

        reportBtn.setOnAction(e -> {
            String report = generateReport();
            try (PrintWriter pw = new PrintWriter(new FileWriter("traffic_report.txt"))) { pw.println(report); }
            catch (IOException ex) { }
            statusLabel.setText("Report generated (traffic_report.txt)");
        });

        box.getChildren().addAll(startBtn, pauseBtn, stepBtn, new Separator(), spawnBtn, spawnEmergency,
                new Separator(), new Label("Weather & Speed:"), rainCB, nightCB, new Label("Global speed scale:"), speedSlider,
                new Separator(), saveBtn, loadBtn, reportBtn);
        return box;
    }

    // Spawn vehicle from node; emergency if true
    private void spawnRandomVehicleAt(Node start, boolean emergency) {
        if (city.nodes.size() < 2) return;
        Node dest;
        do { dest = city.randomNode(); } while (dest == start);
        int id = vehicleCounter.getAndIncrement();
        Vehicle v = new Vehicle(id, start, dest, emergency);
        vehicles.put(id, v);
        // compute initial route
        v.calculateRoute(city);
        statusLabel.setText((emergency ? "Emergency " : "Vehicle ") + id + " spawned from " + start.id + " to " + dest.id);
    }

    // Single time-step of simulation
    private void stepSimulation() {
        // update traffic lights adaptively based on queued vehicles
        for (Node n : city.nodes.values()) n.trafficLight.adaptiveTick();

        // reset congestion queue and update loads
        congestionQueue.clear();
        for (Road r : city.roads) {
            r.updateLoad();
            if (r.getLoad() >= congestionThreshold) congestionQueue.add(r);
        }

        // Handle congestion: redirect vehicles on worst roads
        if (!congestionQueue.isEmpty()) {
            Road worst = congestionQueue.peek();
            // find vehicles on that road and try to reroute
            for (Vehicle v : new ArrayList<>(vehicles.values())) {
                if (v.isOnRoad(worst)) {
                    v.calculateRoute(city); // try to recalc route
                    reportLines.add("Rerouted vehicle " + v.id + " due to congestion on road " + worst.id);
                }
            }
        }

        // Move vehicles
        List<Integer> finished = new ArrayList<>();
        for (Vehicle v : vehicles.values()) {
            v.move(timeStepSeconds, baseSpeed * weatherSpeedFactor);
            if (v.reachedDestination()) {
                finished.add(v.id);
                reportLines.add("Vehicle " + v.id + " reached " + v.destination.id + " in time");
            }
        }
        for (Integer id : finished) vehicles.remove(id);

        // Adaptive light tuning: for each intersection update timings based on arrivals
        for (Node n : city.nodes.values()) n.trafficLight.tuneTimings();
    }

    // Drawing
    private void draw() {
        GraphicsContext gc = canvas.getGraphicsContext2D();
        gc.setFill(Color.web("#eef2f7"));
        gc.fillRect(0, 0, CANVAS_W, CANVAS_H);

        // draw roads
        for (Road r : city.roads) {
            drawRoad(gc, r);
        }
        // draw intersections
        for (Node n : city.nodes.values()) drawNode(gc, n);
        // draw vehicles
        for (Vehicle v : vehicles.values()) drawVehicle(gc, v);

        // status overlay
        gc.setFill(Color.BLACK);
        gc.fillText("Vehicles: " + vehicles.size() + " | Roads: " + city.roads.size(), 10, CANVAS_H - 10);
    }

    private void drawRoad(GraphicsContext gc, Road r) {
        gc.setLineWidth(6);
        Color c = r.getLoad() >= congestionThreshold ? Color.RED : Color.GRAY;
        gc.setStroke(c);
        gc.strokeLine(r.a.x, r.a.y, r.b.x, r.b.y);
        // display load
        double mx = (r.a.x + r.b.x) / 2;
        double my = (r.a.y + r.b.y) / 2;
        gc.setFill(Color.BLACK);
        gc.fillText("L:" + r.getLoad(), mx + 5, my + 5);
    }

    private void drawNode(GraphicsContext gc, Node n) {
        // circle
        gc.setFill(Color.web("#ffffff"));
        gc.fillOval(n.x - 12, n.y - 12, 24, 24);
        gc.setStroke(Color.BLACK);
        gc.strokeOval(n.x - 12, n.y - 12, 24, 24);
        gc.setFill(Color.BLACK);
        gc.fillText(n.id, n.x - 6, n.y + 4);
        // draw traffic light attached
        drawTrafficLight(gc, n.trafficLight, n.x + 16, n.y - 30);
    }

    private void drawTrafficLight(GraphicsContext gc, TrafficLight tl, double x, double y) {
        gc.setFill(Color.BLACK);
        gc.fillRect(x, y, 18, 52);
        // red
        gc.setFill(tl.current == TrafficLight.State.RED ? Color.RED : Color.web("#4d0000"));
        gc.fillOval(x + 2, y + 2, 14, 14);
        // yellow
        gc.setFill(tl.current == TrafficLight.State.YELLOW ? Color.YELLOW : Color.web("#5c4400"));
        gc.fillOval(x + 2, y + 18, 14, 14);
        // green
        gc.setFill(tl.current == TrafficLight.State.GREEN ? Color.LIMEGREEN : Color.web("#013300"));
        gc.fillOval(x + 2, y + 34, 14, 14);
    }

    private void drawVehicle(GraphicsContext gc, Vehicle v) {
        Point2D p = v.getPosition();
        if (p == null) return;
        double x = p.getX(); double y = p.getY();
        gc.setFill(v.isEmergency ? Color.ORANGERED : Color.BLUE);
        gc.fillRect(x - 6, y - 6, 12, 12);
        gc.setFill(Color.WHITE);
        gc.fillText(String.valueOf(v.id), x - 4, y + 4);
    }

    // Reporting
    private String generateReport() {
        StringBuilder sb = new StringBuilder();
        sb.append("SMART CITY TRAFFIC REPORT\n");
        sb.append("Vehicles served: " + (vehicleCounter.get() - 1) + "\n");
        sb.append("Active vehicles: " + vehicles.size() + "\n");
        sb.append("Road congestion threshold: " + congestionThreshold + "\n\n");
        sb.append("Reroute / events:\n");
        for (String l : reportLines) sb.append(l).append("\n");
        return sb.toString();
    }

    // ------------------ Supporting Data Structures ------------------

    // City Graph
    static class CityGraph {
        Map<String, Node> nodes = new LinkedHashMap<>();
        List<Road> roads = new ArrayList<>();
        Random rnd = new Random();

        static CityGraph sampleGraph() {
            CityGraph g = new CityGraph();
            // create a small grid-like sample
            int cols = 5, rows = 3; int idx = 1;
            int marginX = 120, marginY = 100; int stepX = 160, stepY = 140;
            for (int r = 0; r < rows; r++) {
                for (int c = 0; c < cols; c++) {
                    String id = "N" + idx++;
                    double x = marginX + c * stepX;
                    double y = marginY + r * stepY;
                    g.addNode(id, x, y);
                }
            }
            // connect neighbors horizontally and vertically
            List<Node> nodeList = new ArrayList<>(g.nodes.values());
            for (int i = 0; i < nodeList.size(); i++) {
                Node n = nodeList.get(i);
                // connect to right
                if ((i + 1) % cols != 0) g.addRoad(n.id, nodeList.get(i + 1).id, distance(n, nodeList.get(i + 1)));
                // connect down
                if (i + cols < nodeList.size()) g.addRoad(n.id, nodeList.get(i + cols).id, distance(n, nodeList.get(i + cols)));
            }
            return g;
        }

        static double distance(Node a, Node b) { return Math.hypot(a.x - b.x, a.y - b.y); }

        void addNode(String id, double x, double y) { nodes.put(id, new Node(id, x, y)); }

        void addRoad(String fromId, String toId, double length) {
            Node a = nodes.get(fromId); Node b = nodes.get(toId);
            if (a == null || b == null) return;
            Road r1 = new Road(a, b, length); roads.add(r1); a.neighbors.add(r1);
            Road r2 = new Road(b, a, length); roads.add(r2); b.neighbors.add(r2);
        }

        Node randomNode() {
            List<Node> l = new ArrayList<>(nodes.values()); return l.get(rnd.nextInt(l.size()));
        }

        Node findNearestNode(double x, double y) {
            Node best = null; double bestD = Double.MAX_VALUE;
            for (Node n : nodes.values()) {
                double d = Math.hypot(n.x - x, n.y - y);
                if (d < bestD) { bestD = d; best = n; }
            }
            return best;
        }

        // Simple persistence
        void saveToFile(String path) throws IOException {
            try (PrintWriter pw = new PrintWriter(new FileWriter(path))) {
                // nodes
                for (Node n : nodes.values()) pw.println("NODE," + n.id + "," + n.x + "," + n.y);
                // roads (undirected: write once per pair)
                Set<String> seen = new HashSet<>();
                for (Road r : roads) {
                    String key = r.a.id + "-" + r.b.id;
                    String rev = r.b.id + "-" + r.a.id;
                    if (seen.contains(key) || seen.contains(rev)) continue;
                    pw.println("ROAD," + r.a.id + "," + r.b.id + "," + r.length);
                    seen.add(key);
                }
            }
        }

        static CityGraph loadFromFile(String path) throws IOException {
            CityGraph g = new CityGraph();
            try (BufferedReader br = new BufferedReader(new FileReader(path))) {
                String line;
                List<String> roads = new ArrayList<>();
                while ((line = br.readLine()) != null) {
                    if (line.startsWith("NODE,")) {
                        String[] p = line.split(","); g.addNode(p[1], Double.parseDouble(p[2]), Double.parseDouble(p[3]));
                    } else if (line.startsWith("ROAD,")) {
                        roads.add(line);
                    }
                }
                for (String r : roads) {
                    String[] p = r.split(","); g.addRoad(p[1], p[2], Double.parseDouble(p[3]));
                }
            }
            return g;
        }
    }

    // Node (intersection)
    static class Node {
        String id; double x, y;
        List<Road> neighbors = new ArrayList<>();
        TrafficLight trafficLight;
        Node(String id, double x, double y) { this.id = id; this.x = x; this.y = y; this.trafficLight = new TrafficLight(); }
    }

    // Road (edge) - directional
    static class Road {
        static AtomicInteger RID = new AtomicInteger(1);
        int id;
        Node a, b; // from a -> b
        double length; // px as distance
        List<Vehicle> onRoad = new ArrayList<>();

        Road(Node a, Node b, double length) { this.id = RID.getAndIncrement(); this.a = a; this.b = b; this.length = length; }

        int getLoad() { synchronized (onRoad) { return onRoad.size(); } }
        void updateLoad() { /* placeholder for dynamic updates if needed */ }
    }

    // Traffic Light with adaptive timing
    static class TrafficLight {
        enum State { RED, GREEN, YELLOW }
        State current = State.RED;
        // timing in ticks (we'll treat 1 tick = timeStepSeconds)
        int greenTicks = 4, redTicks = 6, yellowTicks = 2;
        int timer = 0;
        int laneDemand = 0; // heuristic: vehicles waiting

        // called each simulation step to progress
        void adaptiveTick() {
            timer++;
            if (current == State.RED && timer >= redTicks) { current = State.GREEN; timer = 0; }
            else if (current == State.GREEN && timer >= greenTicks) { current = State.YELLOW; timer = 0; }
            else if (current == State.YELLOW && timer >= yellowTicks) { current = State.RED; timer = 0; }
        }

        // tune timings based on recent demand
        void tuneTimings() {
            // simple rule: if laneDemand high, increase greenTicks
            if (laneDemand > 5) greenTicks = Math.min(10, greenTicks + 1);
            else if (laneDemand < 2) greenTicks = Math.max(3, greenTicks - 1);
            laneDemand = 0; // reset per tuning interval
        }
    }

    // Vehicle
    class Vehicle {
        int id;
        Node source, destination;
        boolean isEmergency;
        List<Road> route = new ArrayList<>();
        int routeIndex = 0; // currently on routeIndex-th road
        double progressOnRoad = 0.0; // 0..length
        boolean paused = false;

        Vehicle(int id, Node src, Node dst, boolean emergency) {
            this.id = id; this.source = src; this.destination = dst; this.isEmergency = emergency; this.routeIndex = 0; progressOnRoad = 0;
            // place at source node (not on any road)
        }

        void calculateRoute(CityGraph graph) {
            // Use Dijkstra with road cost = length * (1 + alpha*load)
            Map<Node, Double> dist = new HashMap<>();
            Map<Node, Road> prevRoad = new HashMap<>();
            PriorityQueue<Map.Entry<Node, Double>> pq = new PriorityQueue<>(Comparator.comparingDouble(Map.Entry::getValue));
            for (Node n : graph.nodes.values()) dist.put(n, Double.POSITIVE_INFINITY);
            dist.put(source, 0.0);
            pq.add(new AbstractMap.SimpleEntry<>(source, 0.0));
            while (!pq.isEmpty()) {
                Node u = pq.poll().getKey();
                if (u == destination) break;
                for (Road r : u.neighbors) {
                    double loadFactor = 1.0 + 0.5 * r.getLoad();
                    double alt = dist.get(u) + r.length * loadFactor;
                    if (alt < dist.get(r.b)) { dist.put(r.b, alt); prevRoad.put(r.b, r); pq.add(new AbstractMap.SimpleEntry<>(r.b, alt)); }
                }
            }
            // reconstruct
            route.clear();
            Node cur = destination;
            while (!cur.equals(source)) {
                Road pr = prevRoad.get(cur);
                if (pr == null) { route.clear(); break; } // no path
                route.a