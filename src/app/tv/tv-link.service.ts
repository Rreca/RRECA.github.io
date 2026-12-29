import { Injectable, NgZone } from '@angular/core';
import { StoreService } from '../services/store.service';
import { TimerService } from '../services/timer.service';
import { GoalService } from '../services/goal.service';
import { RulesService } from '../services/rules.service';
import { Capacitor, registerPlugin } from '@capacitor/core';
import { generateUUID } from '../utils/utils';
import { FOCUS_MINUTES } from '../services/focus-duration';

export type Action = 'duration' | 'start' | 'short' | 'stop' | 'done';
export interface Board {
  items: { id: string; title: string; minutes: number; step: string; updated: number }[];
  done: number;
  goal: number;
  running: string;
  until: number;
  total: number;
}
interface Snapshot extends Board {
  canSetDuration?: boolean;
  revision: string;
  ack: string;
  message: string;
  clock: number;
  remaining: number;
}
interface EventData { state: string; data: string; }
interface ExitHistory {
  version: string;
  linkLoss: number;
  supported: boolean;
  unavailable?: boolean;
  exits?: {time:number; reason:number}[];
}
interface LanPlugin {
  history(): Promise<ExitHistory>;
  addListener(name: 'link', handler: (value: EventData) => void): Promise<unknown>;
  state(): Promise<{sharing: boolean; phase?: string; error?: string; remembered?:boolean; paused?:boolean; tv?:boolean}>;
  listen(): Promise<void>;
  share(opts: {qr?: string; resume?:boolean; board: Board}): Promise<void>;
  stop(opts?: {forget:boolean}): Promise<void>;
  update(board: Board): Promise<void>;
  send(cmd: {id: string; action: Action; knot: string; revision: string; minutes?: number}): Promise<void>;
}
const lan = registerPlugin<LanPlugin>('TvLan');

@Injectable({providedIn: 'root'})
export class TvLinkService {
  readonly canCheckExits = Capacitor.getPlatform() === 'android';
  diagnostics = '';

  async checkExits() {
    const reasons: Record<number,string> = {
      0:'Motivo desconocido', 1:'Salida solicitada por la app', 2:'Proceso detenido por una señal',
      3:'Memoria insuficiente', 4:'Fallo de la app', 5:'Fallo de código nativo',
      6:'La app dejó de responder', 7:'No se pudo iniciar', 8:'Cambio de permisos',
      9:'Uso excesivo de recursos', 10:'Cierre solicitado por el usuario o el sistema',
      11:'Usuario del dispositivo detenido', 12:'Se detuvo una dependencia',
      13:'Otro motivo', 14:'Proceso suspendido por Android', 15:'Cambio de estado de la app',
      16:'Actualización de la app'
    };
    const date = (time:number) => new Date(time).toLocaleString('es-AR');
    try {
      const h = await lan.history();
      const lines = ['Versión instalada ' + h.version];
      if (h.linkLoss) lines.push('Última desconexión de TV registrada · ' + date(h.linkLoss));
      if (!h.supported) lines.push('El historial de cierres requiere Android 11 o posterior.');
      else if (h.unavailable) lines.push('Android no pudo consultar los cierres.');
      else if (!h.exits?.length) lines.push('Android no devolvió cierres recientes.');
      else {
        lines.push('Cierres recientes de Nudos, incluidas versiones anteriores');
        for (const exit of h.exits) {
          lines.push(date(exit.time) + ' · ' + (reasons[exit.reason] || 'Otro motivo') + ' (' + exit.reason + ')');
        }
      }
      this.diagnostics = lines.join('\n');
    } catch { this.diagnostics = 'No se pudo consultar el historial de Android.'; }
  }
  hosting = false;
  remembered = false;
  private retry?: ReturnType<typeof setTimeout>;
  connecting = false;
  private watchdog?: ReturnType<typeof setTimeout>;
  private check?: ReturnType<typeof setInterval>;
  scanning = false;
  listening = false;
  qr = '';
  status = '';
  remote?: Snapshot;
  pending = '';
  private preview?: HTMLVideoElement;
  private generation = 0;
  private lastBoard = '';
  private readonly ready: Promise<unknown>;

  constructor(private store: StoreService, private timer: TimerService, private goal: GoalService,
              private rules: RulesService, private zone: NgZone) {
    this.ready = Capacitor.isNativePlatform()
      ? lan.addListener('link', event => this.zone.run(() => this.onEvent(event))) : Promise.resolve();
    if (Capacitor.isNativePlatform()) {
      void this.ready.then(() => lan.state()).then(({sharing,phase,remembered,paused,tv}) => {
        this.remembered = !!remembered;
        if (sharing) this.onEvent({state:'sharing', data:''});
        else if (phase === 'waiting') this.onEvent({state:'waiting',data:''});
        else if (phase && !this.hosting && !this.scanning) this.monitor(phase);
        else if (remembered && !paused && !this.listening && !this.scanning) {
          if (tv) void this.listen();
          else void this.resumePhone();
        }
      });
      this.store.knots$.subscribe(() => this.publish());
      this.timer.state$.subscribe(() => this.publish());
    }
  }

  async resumePhone() {
    if (!this.remembered || this.hosting) return;
    this.hosting = true;
    this.status = 'Buscando la TV guardada…';
    try { await lan.share({resume:true,board:this.local()}); }
    catch { this.reset(); this.status = 'Tocá Reanudar para volver a conectar la TV.'; }
  }

  local(): Board {
    const t = this.timer.snapshot;
    const knots = this.store.getKnots();
    const items = knots.filter(k => ['DOING','UNLOCKABLE'].includes(k.status) ||
      (t.running && k.id === t.knotId && k.status !== 'DONE' && k.status !== 'ARCHIVED'))
      .sort((a,b) => Number(b.status === 'DOING') - Number(a.status === 'DOING'))
      .map(k => ({id:k.id, title:k.title, minutes:5, step:k.nextStep || '', updated:k.updatedAt}));
    return {items, done:this.goal.countDoneToday(knots), goal:this.goal.getDailyGoal(),
      running:t.running ? t.knotId || '' : '', until:t.running ? t.endAt : 0, total:t.totalSeconds};
  }

  apply(action: Action, id: string, minutes?: number) {
    const item = this.local().items.find(k => k.id === id);
    if (!item) throw Error('El nudo ya no está disponible.');
    const t = this.timer.snapshot;
    if (action === 'duration') {
      if (!t.running || t.knotId !== id) throw Error('El reloj ya no está activo.');
      if (!FOCUS_MINUTES.some(value => value === minutes)) throw Error('Duración inválida.');
      this.timer.stop('CHANGE_DURATION');
      this.timer.start(id, minutes);
    } else if (action === 'stop') {
      if (t.running && t.knotId === id) this.timer.stop('TV');
    } else if (action === 'done') {
      if (t.running && t.knotId === id) this.timer.stop('TV_DONE');
      this.rules.transitionToDone(id, true);
    } else {
      if (t.running) throw Error('Ya hay un temporizador activo.');
      this.timer.start(id, action === 'short' ? 2 : item.minutes);
    }
  }

  publish() {
    if (!this.hosting) return;
    const board = this.local();
    const json = JSON.stringify(board);
    if (json === this.lastBoard) return;
    this.lastBoard = json;
    void lan.update(board);
  }

  private monitor(phase: string) {
    this.stopMonitoring();
    this.connecting = this.hosting = true;
    const version = this.generation;
    let idleChecks = 0;
    this.onEvent({state:'connecting',data:phase});
    this.check = setInterval(() => {
      void lan.state().then(state => {
        if (!this.connecting || version !== this.generation) return;
        if (state.sharing) this.onEvent({state:'sharing',data:''});
        else if (state.phase) this.onEvent({state:'connecting',data:state.phase});
        else if (state.error) this.onEvent({state:'closed',data:state.error});
        else if (++idleChecks >= 4) {
          this.disconnect();
          this.status = 'El servicio de TV no arrancó en el celular. Cerrá Nudos, volvé a abrirlo y escaneá otro QR.';
        }
      }).catch(() => { /* The watchdog also handles an unresponsive bridge. */ });
    }, 1000);
    this.watchdog = setTimeout(() => {
      if (!this.connecting || version !== this.generation) return;
      this.disconnect();
      this.status = 'Se agotó el tiempo de conexión. Generá un QR nuevo en la TV y reintentá.';
    }, 22000);
  }

  private stopMonitoring() {
    clearTimeout(this.watchdog);
    clearInterval(this.check);
    this.connecting = false;
  }

  private onEvent(event: EventData) {
    if (event.state === 'closed') {
      const active = this.hosting || this.listening;
      const retry = this.listening && this.remembered;
      this.reset();
      if (retry) {
        this.listening = true;
        this.status = 'Esperando al celular guardado…';
        this.retry = setTimeout(() => void this.listen(), 3000);
      } else if (active) {
        this.status = event.data || (this.remembered ? 'Vínculo en pausa.' : 'Sin vínculo. Revisá la red local y generá un QR nuevo.');
      }
    } else if (event.state === 'waiting') {
      this.stopMonitoring();
      this.remembered = true;
      if (!this.listening) this.hosting = true;
      this.status = this.listening ? 'Esperando al celular guardado…' : 'Vínculo guardado. Esperando que abras Nudos TV…';
    } else if (event.state === 'connecting' && this.connecting) {
      const steps: Record<string,string> = {
        service:'Iniciando el servicio de TV en el celular…',
        wifi:'Servicio iniciado · Comprobando WiFi…',
        network:'1/3 · Buscando la TV en la red local…',
        tls:'2/3 · Verificando la conexión segura…',
        pair:'3/3 · Esperando confirmación de la TV…'
      };
      this.status = steps[event.data] || 'Preparando el vínculo por WiFi…';
    } else if (event.state === 'sharing') {
      this.stopMonitoring();
      this.remembered = true;
      this.hosting = true;
      this.status = 'Compartiendo por WiFi. Podés bloquear el celular.';
      this.publish();
    } else if (this.listening && event.state === 'qr') {
      void this.drawQR(event.data);
    } else if (this.listening && event.state === 'handshake') {
      this.status = 'Falló la conexión segura (' + event.data + '). ' +
        (this.remembered ? 'Reintentando…' : 'Volvé a escanear el QR.');
    } else if (this.listening && event.state === 'paired') {
      this.remembered = true;
      this.qr = '';
      this.status = 'Recibiendo nudos…';
    } else if (this.listening && event.state === 'board') {
      try {
        const b: Snapshot = JSON.parse(event.data);
        if (!Array.isArray(b.items) || !b.revision || !Number.isFinite(b.remaining)) throw Error();
        // The TV clock may differ from the phone clock. Keep one local deadline per timer.
        b.until = !b.clock ? 0 : this.remote?.clock === b.clock ? this.remote.until : Date.now() + b.remaining;
        this.remote = b;
        if (this.pending === b.ack) this.pending = '';
        this.status = b.message;
      } catch { this.disconnect(); }
    }
  }

  async listen() {
    clearTimeout(this.retry);
    this.listening = true;
    this.status = this.remembered ? 'Buscando el celular guardado…' : 'Preparando el QR…';
    try {
      await this.ready;
      if (this.listening) await lan.listen();
    } catch { this.reset(); this.status = 'Se necesita Nudos TV en una red local.'; }
  }

  private async drawQR(data: string) {
    const version = this.generation;
    const mod = await import('qrcode-generator');
    if (!this.listening || this.remote || version !== this.generation) return;
    const factory = (mod as unknown as {default?: typeof mod}).default || mod;
    const code = factory(0, 'M');
    code.addData(data);
    code.make();
    this.qr = code.createDataURL(8, 32);
    this.status = 'QR válido por 3 minutos · El vínculo quedará guardado';
  }

  async scan(video: HTMLVideoElement) {
    this.cancelScan();
    const version = this.generation;
    this.preview = video;
    this.scanning = true;
    this.status = 'Apuntá al QR de Nudos TV.';
    try {
      const stream = await navigator.mediaDevices.getUserMedia({video:{facingMode:{ideal:'environment'}}});
      if (version !== this.generation) { stream.getTracks().forEach(t => t.stop()); return; }
      video.srcObject = stream;
      await video.play();
      const decode = (await import('jsqr')).default;
      const canvas = document.createElement('canvas');
      const ctx = canvas.getContext('2d')!;
      while (version === this.generation) {
        if (document.hidden) { this.cancelScan(); return; }
        const scale = Math.min(1, 960 / Math.max(video.videoWidth, video.videoHeight));
        canvas.width = video.videoWidth * scale;
        canvas.height = video.videoHeight * scale;
        if (canvas.width && canvas.height) {
          ctx.drawImage(video, 0, 0, canvas.width, canvas.height);
          const frame = ctx.getImageData(0, 0, canvas.width, canvas.height);
          const qr = decode(frame.data, frame.width, frame.height, {inversionAttempts:'dontInvert'})?.data;
          if (qr?.startsWith('NUDOS1|')) {
            this.cancelScan();
            this.status = 'Actualizá Nudos TV a 13.4 para guardar el vínculo.';
            return;
          }
          if (qr?.startsWith('NUDOS2|')) {
            this.cancelScan();
            this.monitor('service');
            try { await lan.share({qr, board:this.local()}); }
            catch (error) {
              if (!this.connecting) return;
              this.reset();
              const reason = (error as Error)?.message;
              this.status = reason?.startsWith('Android') ? reason : 'No se pudo iniciar el vínculo en el celular.';
            }
            return;
          }
        }
        await new Promise(resolve => setTimeout(resolve, 170));
      }
    } catch {
      if (version !== this.generation) return;
      this.cancelScan();
      this.status = 'No se pudo leer el QR. Revisá el permiso de cámara.';
    }
  }

  cancelScan() {
    if (!this.scanning) return;
    this.generation++;
    this.scanning = false;
    this.status = '';
    if (this.preview) {
      (this.preview.srcObject as MediaStream | null)?.getTracks().forEach(t => t.stop());
      this.preview.srcObject = null;
      this.preview = undefined;
    }
  }

  private reset() {
    clearTimeout(this.retry);
    this.stopMonitoring();
    this.cancelScan();
    this.generation++;
    this.remote = undefined;
    this.hosting = this.listening = false;
    this.status = this.pending = this.qr = this.lastBoard = '';
  }

  disconnect(forget = false) {
    this.reset();
    if (forget) this.remembered = false;
    void lan.stop({forget});
  }

  async send(action: Action, knot: string, minutes?: number) {
    const b = this.remote;
    if (!b || this.pending || !b.items.some(item => item.id === knot)) return;
    if (action === 'duration' && (b.running !== knot || !FOCUS_MINUTES.some(value => value === minutes))) return;
    if (!b.canSetDuration && (action === 'duration' ||
        (action === 'start' && b.items.find(item => item.id === knot)?.minutes !== 5))) {
      this.status = 'Actualizá Nudos en el celular para usar el reloj de la TV.';
      return;
    }
    this.pending = generateUUID();
    try { await lan.send({id:this.pending, action, knot, revision:b.revision, minutes}); }
    catch { if (this.remote) this.onEvent({state:'closed',data:''}); }
  }
}
