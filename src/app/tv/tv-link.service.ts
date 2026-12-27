import { Injectable } from '@angular/core';
import { StoreService } from '../services/store.service';
import { TimerService } from '../services/timer.service';
import { GoalService } from '../services/goal.service';
import { RulesService } from '../services/rules.service';
import { GistSyncService } from '../services/gist-sync.service';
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
interface Snapshot extends Board { session: string; ack: string; message: string; published: number; }
interface Command {
  session: string; id: string; action: Action; knot: string; updated: number; at: number; until: number;
}
interface Credentials { id: string; token: string; }
const BOARD = 'nudos-tv.json';
const COMMAND = 'nudos-tv-action.json';

async function request(auth: Credentials, file: string, value?: object) {
  if (!/^[a-f0-9]{5,64}$/i.test(auth.id) || !auth.token) throw Error('Revisá ID y token.');
  const controller = new AbortController();
  const timeout = setTimeout(() => controller.abort(), 12000);
  try {
    const response = await fetch('https://api.github.com/gists/' + auth.id, {
      signal: controller.signal, cache: 'no-store', redirect: 'error',
      headers: { Authorization: 'Bearer ' + auth.token, 'Content-Type': 'application/json' },
      ...(value ? { method: 'PATCH', body: JSON.stringify({files: {[file]: {content: JSON.stringify(value)}}}) } : {})
    });
    if (!response.ok) throw Error('Revisá conexión, ID y permisos del token.');
    const gist = await response.json();
    if (gist.public !== false || gist.fork_of) throw Error('Usá un Gist secreto propio.');
    if (value) return;
    const source = gist.files[file];
    if (source?.truncated) throw Error('Archivo de TV demasiado grande.');
    return source ? JSON.parse(source.content) : null;
  } finally { clearTimeout(timeout); }
}

@Injectable({providedIn: 'root'})
export class TvLinkService {
  hosting = false;
  status = '';
  remote?: Snapshot;
  pending = '';
  private auth?: Credentials;
  private interval?: ReturnType<typeof setInterval>;
  private busy = false;
  private sent = '';
  private ack = '';
  private message = '';
  private session = '';
  private pendingAt = 0;
  private published = 0;

  constructor(private store: StoreService, private timer: TimerService, private goal: GoalService,
              private rules: RulesService, private gist: GistSyncService) {}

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

  host() {
    this.disconnect();
    this.hosting = true;
    this.session = generateUUID();
    this.begin({id:this.gist.getGistId(), token:this.gist.getToken()});
  }

  connect(id: string, token: string) {
    this.disconnect();
    this.begin({id:id.trim(), token:token.trim()});
  }

  private begin(auth: Credentials) {
    this.auth = auth;
    this.status = 'Conectando…';
    void this.poll(auth);
    this.interval = setInterval(() => void this.poll(auth), 8000);
  }

  disconnect() {
    clearInterval(this.interval);
    this.auth = this.remote = undefined;
    this.hosting = this.busy = false;
    this.status = this.pending = this.sent = this.ack = this.message = '';
  }

  async send(action: Action, knot: string) {
    const auth = this.auth, b = this.remote;
    const item = b?.items.find(k => k.id === knot);
    if (!auth || !b || !item || this.pending) return;
    this.pending = generateUUID();
    this.pendingAt = Date.now();
    const cmd: Command = {session:b.session, id:this.pending, knot, action, updated:item.updated,
      at:this.pendingAt, until:b.until};
    try { await request(auth, COMMAND, cmd); }
    catch { if (auth === this.auth) { this.pending = ''; this.status = 'Sin confirmar. Revisá la conexión.'; } }
  }

  private async poll(auth: Credentials) {
    if (this.busy || document.hidden || auth !== this.auth) return;
    this.busy = true;
    try {
      if (this.hosting) {
        const cmd: Command | null = await request(auth, COMMAND);
        if (auth !== this.auth) return;
        if (cmd && cmd.session === this.session && cmd.id && cmd.id !== this.ack) {
          this.ack = cmd.id;
          this.message = '';
          const b = this.local();
          if (!(Math.abs(Date.now() - cmd.at) < 45000) || cmd.until !== b.until ||
              !b.items.some(k => k.id === cmd.knot && k.updated === cmd.updated) ||
              !['start','short','done','stop'].includes(cmd.action)) {
            this.message = 'El estado cambió. Intentá otra vez.';
          } else {
            try { this.apply(cmd.action, cmd.knot); }
            catch (e) { this.message = (e as Error).message; }
          }
        }
        const board = {...this.local(), session:this.session, ack:this.ack, message:this.message};
        const json = JSON.stringify(board);
        if (this.sent !== json || Date.now() - this.published > 120000) {
          const published = Date.now();
          await request(auth, BOARD, {...board, published});
          if (auth !== this.auth) return;
          this.published = published;
          this.sent = json;
        }
        this.status = 'Compartiendo con TV · mantené Nudos abierto';
      } else {
        const b: Snapshot = await request(auth, BOARD);
        if (auth !== this.auth) return;
        if (!b?.session || !Array.isArray(b.items) || !(Math.abs(Date.now() - b.published) < 160000)) {
          throw Error('Activá Compartir con TV en el celular.');
        }
        this.remote = b;
        this.status = b.message || '';
        if (this.pending && b.ack === this.pending) this.pending = '';
        if (this.pending && Date.now() - this.pendingAt > 50000) {
          this.pending = '';
          this.status = 'Sin respuesta. Abrí Nudos en el celular.';
        }
      }
    } catch (e) {
      if (auth === this.auth) this.status = e instanceof TypeError ? 'Sin conexión. Reintentando…' : (e as Error).message;
    } finally {
      if (auth === this.auth) this.busy = false;
    }
  }
}
