import { Injectable } from '@angular/core';
import { StoreService } from '../services/store.service';
import { TimerService } from '../services/timer.service';
import { GoalService } from '../services/goal.service';
import { RulesService } from '../services/rules.service';
import { Capacitor, registerPlugin } from '@capacitor/core';
import { generateUUID } from '../utils/utils';

export type Action = 'start' | 'short' | 'stop' | 'done';
export interface Board {
  items: { id: string; title: string; minutes: number; step: string; updated: number }[];
  done: number;
  goal: number;
  running: string;
  until: number;
  total: number;
}
interface Snapshot extends Board {
  revision: string;
  ack: string;
  message: string;
  clock: number;
  remaining: number;
}
interface EventData { state: string; data: string; }
interface LanPlugin {
  addListener(name: 'link', handler: (value: EventData) => void): Promise<unknown>;
  state(): Promise<{sharing: boolean}>;
  listen(): Promise<void>;
  share(opts: {qr: string; board: Board}): Promise<void>;
  stop(): Promise<void>;
  update(board: Board): Promise<void>;
  send(cmd: {id: string; action: Action; knot: string; revision: string}): Promise<void>;
}
const lan = registerPlugin<LanPlugin>('TvLan');

@Injectable({providedIn: 'root'})
export class TvLinkService {
  hosting = false;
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
              private rules: RulesService) {
    this.ready = Capacitor.isNativePlatform()
      ? lan.addListener('link', event => this.onEvent(event)) : Promise.resolve();
    if (Capacitor.isNativePlatform()) {
      void this.ready.then(() => lan.state()).then(({sharing}) => {
        if (sharing) this.onEvent({state:'sharing', data:''});
      });
      this.store.knots$.subscribe(() => this.publish());
      this.timer.state$.subscribe(() => this.publish());
    }
  }

  local(): Board {
    const t = this.timer.snapshot;
    const knots = this.store.getKnots();
    const items = knots.filter(k => ['DOING','UNLOCKABLE'].includes(k.status) || (t.running && k.id === t.knotId))
      .sort((a,b) => Number(b.status === 'DOING') - Number(a.status === 'DOING'))
      .map(k => ({id:k.id, title:k.title, minutes:k.estMinutes || 25, step:k.nextStep || '', updated:k.updatedAt}));
    return {items, done:this.goal.countDoneToday(knots), goal:this.goal.getDailyGoal(),
      running:t.running ? t.knotId || '' : '', until:t.running ? t.endAt : 0, total:t.totalSeconds};
  }

  apply(action: Action, id: string) {
    const item = this.local().items.find(k => k.id === id);
    if (!item) throw Error('El nudo ya no está disponible.');
    const t = this.timer.snapshot;
    if (action === 'stop') {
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

  private onEvent(event: EventData) {
    if (event.state === 'closed') {
      const active = this.hosting || this.listening;
      this.reset();
      if (active) this.status = 'Sin vínculo. Revisá la red local y generá un QR nuevo.';
    } else if (event.state === 'sharing') {
      this.hosting = true;
      this.status = 'Compartiendo por WiFi. Podés bloquear el celular.';
      this.publish();
    } else if (this.listening && event.state === 'qr') {
      void this.drawQR(event.data);
    } else if (this.listening && event.state === 'paired') {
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
    this.listening = true;
    this.status = 'Preparando el QR…';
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
    this.status = 'QR válido por 3 minutos · Un celular por sesión';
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
            this.hosting = true;
            this.status = 'Conectando con la TV…';
            try { await lan.share({qr, board:this.local()}); }
            catch { this.reset(); this.status = 'No se pudo conectar con la TV.'; }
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
    this.cancelScan();
    this.generation++;
    this.remote = undefined;
    this.hosting = this.listening = false;
    this.status = this.pending = this.qr = this.lastBoard = '';
  }

  disconnect() {
    this.reset();
    void lan.stop();
  }

  async send(action: Action, knot: string) {
    const b = this.remote;
    if (!b || this.pending || !b.items.some(item => item.id === knot)) return;
    this.pending = generateUUID();
    try { await lan.send({id:this.pending, action, knot, revision:b.revision}); }
    catch { this.disconnect(); this.status = 'Se perdió la conexión.'; }
  }
}
