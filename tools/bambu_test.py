#!/usr/bin/env python3
"""
Prueba la P1S directamente por MQTT (LAN o nube), sin la app.
Sirve para comprobar que la impresora acepta cada comando y ver su respuesta exacta.

Requisitos:  pip install paho-mqtt

LAN (IP, nº de serie y código de acceso de la pantalla de la P1S):
  python tools/bambu_test.py lan --ip 192.168.0.16 --serial 01S00A... --access 12345678

Nube (token de la cuenta Bambu y uid numérico; NO se guardan en el repo):
  set BAMBU_TOKEN=eyJhbGci...          (Windows: set / PowerShell: $env:BAMBU_TOKEN)
  python tools/bambu_test.py cloud --uid 123456789 --serial 01S00A... [--host us.mqtt.bambulab.com]

Por defecto solo hace pruebas seguras (estado, luz, temperatura igual a la actual).
Con --move hace un movimiento de 1 mm en X: úsalo SOLO con la impresora parada y libre.
"""
import argparse
import json
import os
import ssl
import sys
import threading
import time

try:
    import paho.mqtt.client as mqtt
except ImportError:
    sys.exit("Falta paho-mqtt: pip install paho-mqtt")


class Printer:
    def __init__(self, host, user, password, serial, user_id=None):
        self.serial = serial
        self.user_id = user_id          # solo en nube
        self.seq = 0
        self.last = {}                  # último "print" recibido en report
        self.replies = []               # respuestas a las órdenes (print y system)
        self.lock = threading.Lock()
        self.connected = threading.Event()
        self.c = mqtt.Client(client_id=f"p1s-test-{int(time.time())}")
        self.c.username_pw_set(user, password)
        self.c.tls_set(cert_reqs=ssl.CERT_NONE)   # la P1S usa certificado propio
        self.c.tls_insecure_set(True)
        self.c.on_connect = self._on_connect
        self.c.on_message = self._on_message
        self.c.connect(host, 8883, keepalive=30)
        self.c.loop_start()
        if not self.connected.wait(12):
            sys.exit(f"No se pudo conectar a {host}:8883 (ver usuario/contraseña/red)")

    def _on_connect(self, client, userdata, flags, rc, *a):
        if rc != 0:
            print(f"  ! conexión rechazada, código {rc}")
            return
        client.subscribe(f"device/{self.serial}/report", 0)
        self.connected.set()

    def _on_message(self, client, userdata, msg):
        try:
            data = json.loads(msg.payload.decode())
        except Exception:
            return
        with self.lock:
            for r in data.values():
                if not isinstance(r, dict):
                    continue
                if r is data.get("print"):
                    self.last.update(r)
                if r.get("command") != "push_status" and (
                        "result" in r or "reason" in r or "err_code" in r):
                    self.replies.append(r)

    def send(self, body):
        """Envía un comando. Devuelve el sequence_id usado."""
        self.seq += 1
        key = next(iter(body))
        body[key]["sequence_id"] = str(self.seq)
        if self.user_id:
            body[key]["user_id"] = self.user_id
        self.c.publish(f"device/{self.serial}/request", json.dumps(body), qos=0)
        return str(self.seq)

    def pushall(self):
        self.send({"pushing": {"command": "pushall"}})
        time.sleep(2)

    def gcode(self, line):
        return self.send({"print": {"command": "gcode_line", "param": line + "\n"}})

    def light(self, on):
        return self.send({"system": {"command": "ledctrl", "led_node": "chamber_light",
                                     "led_mode": "on" if on else "off", "led_on_time": 500,
                                     "led_off_time": 500, "loop_times": 0, "interval_time": 0}})


def show(title, value):
    print(f"\n== {title}\n{value}")


def describe(r):
    """Resume una respuesta: ACEPTADO/RECHAZADO y el mensaje exacto de la impresora."""
    code = int(r.get("err_code") or 0)
    result = str(r.get("result", "")).lower()
    if code or result == "fail":
        verdict = "RECHAZADO"
        if code:
            h = f"{code & 0xFFFFFFFF:08X}"
            verdict += f" (error {h[:4]}-{h[4:]})"
        if code == 0x05024007:
            verdict += " - activa Solo LAN y Modo desarrollador en la impresora"
    elif result == "success":
        verdict = "ACEPTADO"
    else:
        verdict = "RESPUESTA"
    return f"{verdict}: {json.dumps(r, ensure_ascii=False)}"


def wait_reply(p, seconds=4):
    """Espera, y devuelve (y vacía) las respuestas recibidas desde la prueba anterior."""
    time.sleep(seconds)
    with p.lock:
        got, p.replies = p.replies, []
    return "\n".join(describe(r) for r in got) or "ninguna respuesta"


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("mode", choices=["lan", "cloud"])
    ap.add_argument("--ip")
    ap.add_argument("--access")
    ap.add_argument("--uid", help="uid numérico de la cuenta (cloud)")
    ap.add_argument("--host", default="us.mqtt.bambulab.com")
    ap.add_argument("--serial", required=True)
    ap.add_argument("--move", action="store_true", help="prueba un movimiento de 1 mm en X")
    a = ap.parse_args()

    if a.mode == "lan":
        if not (a.ip and a.access):
            sys.exit("En LAN hacen falta --ip y --access")
        p = Printer(a.ip, "bblp", a.access, a.serial)
    else:
        token = os.environ.get("BAMBU_TOKEN", "")
        if not (token and a.uid):
            sys.exit("En nube hacen falta BAMBU_TOKEN (variable de entorno) y --uid")
        p = Printer(a.host, f"u_{a.uid}", token, a.serial, user_id=a.uid)
    print(f"Conectado en modo {a.mode}.")

    p.pushall()
    with p.lock:
        st = dict(p.last)
    show("Estado", {k: st.get(k) for k in
                    ("gcode_state", "nozzle_temper", "nozzle_target_temper",
                     "bed_temper", "bed_target_temper", "mc_percent") if k in st}
         or "(sin datos: el pushall no devolvió estado)")

    # 1) Luz: encender y apagar
    p.light(True); time.sleep(2)
    p.light(False); time.sleep(2)
    show("Luz (encender/apagar)", wait_reply(p, 1))

    # 2) Temperatura: fijar la actual (no cambia nada)
    with p.lock:
        cur_n = p.last.get("nozzle_target_temper", 0)
        cur_b = p.last.get("bed_target_temper", 0)
    p.gcode(f"M104 S{int(cur_n)}")
    p.gcode(f"M140 S{int(cur_b)}")
    show("Temperatura (fijar al valor actual)", wait_reply(p, 3))

    # 3) Movimiento (opcional)
    if a.move:
        print("\nMovimiento de 1 mm en X: confirma que la impresora está libre.")
        p.gcode("G91\nG1 X1 F3000\nG90")     # un solo mensaje, igual que la app
        show("Movimiento X+1", wait_reply(p, 4))
    else:
        print("\n(Movimiento omitido. Añade --move para probarlo.)")

    print("\nFIN. Copia esta salida y pásala a Claude.")
    p.c.loop_stop()
    p.c.disconnect()


if __name__ == "__main__":
    main()
