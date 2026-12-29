import { CommonModule } from '@angular/common';
import { Component, HostListener, OnDestroy, OnInit } from '@angular/core';
import { FormsModule } from '@angular/forms';
import { StoreService } from '../services/store.service';
import { TimerService } from '../services/timer.service';
import { generateUUID } from '../utils/utils';
import { FOCUS_MINUTES } from '../services/focus-duration';
import { Action, Board, TvLinkService } from './tv-link.service';

type Page = 'home' | 'link' | 'new' | 'unlock' | 'idea' | 'focus' | 'confirm' | 'check';

@Component({
  standalone: true, imports:[CommonModule, FormsModule],
  templateUrl:'./tv.page.html', styleUrls:['./tv.page.scss']
})
export class TvPage implements OnInit, OnDestroy {
  readonly minuteOptions = FOCUS_MINUTES;
  page: Page = 'home';
  board: Board = this.link.local();
  selected = '';
  title = '';
  private wasLinked = false;
  error = '';
  now = Date.now();
  mode = 0;
  idea = 0;
  waiting = false;
  private tick?: ReturnType<typeof setInterval>;
  readonly labels = ['No sé cómo empezar','No tengo ganas','Tengo miedo','Estoy abrumado'];
  readonly ideas = [
    ['Abrí el archivo o prepará una herramienta.', 'Escribí solo la primera línea.', 'Elegí el paso más corto.'],
    ['Probá dos minutos. Después podés parar.', 'Empezá por la parte más fácil.', 'Despejá un rincón para trabajar.'],
    ['Hacé un borrador para vos.', 'Probá sin corregir nada todavía.', 'Anotá una duda para resolver después.'],
    ['Elegí solo un nudo. El resto puede esperar.', 'Cerrá lo que no necesites.', 'Hacé una cosa durante dos minutos.']
  ];

  constructor(public link: TvLinkService, public timer: TimerService, private store: StoreService) {}

  get current(): Board['items'][number] | undefined {
    return this.board.items.find(i => i.id === this.selected) || this.board.items[0];
  }
  itemId(_: number, item: Board['items'][number]) { return item.id; }
  get left() { return Math.max(0, Math.ceil((this.board.until - this.now) / 1000)); }
  get linked() { return !!this.link.remote; }

  ngOnInit() {
    this.update();
    this.tick = setInterval(() => this.update(), 500);
    this.focusFirst();
  }

  ngOnDestroy() {
    clearInterval(this.tick);
    // Android closes the socket. Only an explicit user action pauses the saved link.
  }

  private update() {
    const previous = this.board;
    this.now = Date.now();
    this.board = this.link.remote || this.link.local();
    if (this.wasLinked && !this.linked) {
      this.selected = '';
      this.go('home');
    }
    this.wasLinked = this.linked;
    if (!this.linked && this.link.remembered && this.link.listening && !this.waiting) {
      this.waiting = true;
      this.go('link');
    }
    if (this.waiting && this.linked) {
      this.waiting = false;
      this.selected = '';
      this.go('home');
    }
    if (this.board.running && this.board.until > this.now && this.board.until !== previous.until) {
      this.selected = this.board.running;
      this.go('focus');
    } else if (this.page === 'focus' && !this.left) {
      this.go(previous.until && previous.until <= this.now ? 'check' : 'home');
    }
    if (this.page === 'confirm' && !this.board.items.some(i => i.id === this.selected)) this.go('home');
    if (!document.activeElement || document.activeElement === document.body) this.focusFirst();
  }

  go(page: Page) {
    this.page = page;
    this.error = '';
    if (page === 'new') this.title = '';
    if (page === 'confirm' && this.current) this.selected = this.current.id;
    this.focusFirst();
  }

  private focusFirst() {
    setTimeout(() => {
      const selected = document.querySelector<HTMLElement>('main.tv .durations [aria-pressed="true"]');
      (selected || document.querySelector<HTMLElement>('main.tv input, main.tv button:not(:disabled)'))?.focus();
    });
  }

  create() {
    const title = this.title.trim();
    if (!title) { this.error = 'Escribí un título.'; return; }
    if (this.linked || this.board.items.length >= 3) { this.error = 'Terminá un nudo para liberar espacio.'; return; }
    const now = Date.now();
    this.selected = generateUUID();
    this.store.createKnot({id:this.selected, title, status:'UNLOCKABLE', context:'ANY',
      blockReason:'NONE', weight:2, impact:3, estMinutes:5, createdAt:now, updatedAt:now, lastTouchedAt:now});
    this.update();
    this.go('home');
  }

  setMinutes(minutes: number) {
    if (this.wasLinked !== this.linked || !this.left || this.link.pending) return;
    const id = this.board.running;
    if (!id || this.board.total === minutes * 60) return;
    this.error = '';
    if (this.linked) {
      void this.link.send('duration', id, minutes);
    } else {
      try {
        this.link.apply('duration', id, minutes);
        this.update();
      } catch (e) { this.error = (e as Error).message; }
    }
  }

  act(action: Exclude<Action, 'duration'>) {
    if (this.wasLinked !== this.linked) { this.update(); return; }
    const id = action === 'stop' ? this.board.running : this.current?.id;
    if (!id || this.link.pending) return;
    if (this.linked) {
      void this.link.send(action, id);
      this.go('home');
    } else {
      try {
        this.link.apply(action, id);
        this.go('home');
        this.update();
      } catch (e) { this.error = (e as Error).message; }
    }
  }

  choose(id: string) { this.selected = id; this.go('home'); }
  next() {
    const list = this.board.items;
    if (this.current) this.selected = list[(list.indexOf(this.current) + 1) % list.length].id;
  }

  connect() {
    this.go('link');
    this.waiting = true;
    void this.link.listen();
  }

  disconnect(forget = false) {
    this.link.disconnect(forget);
    this.waiting = false;
    this.selected = '';
    this.go('home');
    this.update();
  }

  back() {
    if (this.page === 'link') this.disconnect();
    else this.go(this.page === 'idea' ? 'unlock' : 'home');
  }

  @HostListener('window:tvback', ['$event'])
  backKey(event: Event) {
    // Let Android exit while waiting, preserving auto-connect on the next launch.
    if (this.page === 'link' && this.link.remembered) return;
    if (this.page !== 'home') { event.preventDefault(); this.back(); }
  }

  @HostListener('document:keydown', ['$event'])
  key(event: KeyboardEvent) {
    if (event.key === 'Escape') { this.backKey(event); return; }
    if (!event.key.startsWith('Arrow')) return;
    const active = document.activeElement as HTMLElement;
    const horizontal = ['ArrowLeft','ArrowRight'].includes(event.key);
    if (horizontal && active instanceof HTMLInputElement) return;
    event.preventDefault();
    const sign = ['ArrowLeft','ArrowUp'].includes(event.key) ? -1 : 1;
    const from = active.getBoundingClientRect();
    let best = Infinity;
    let target: HTMLElement | undefined;
    document.querySelectorAll<HTMLElement>('main.tv button:not(:disabled),main.tv input').forEach(el => {
      const r = el.getBoundingClientRect();
      const dx = (r.left + r.right - from.left - from.right) / 2;
      const dy = (r.top + r.bottom - from.top - from.bottom) / 2;
      const distance = sign * (horizontal ? dx : dy);
      const score = distance + 3 * Math.abs(horizontal ? dy : dx);
      if (distance > 2 && score < best) { best = score; target = el; }
    });
    target?.focus();
  }
}
