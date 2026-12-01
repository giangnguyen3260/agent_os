import {HttpClient, HttpErrorResponse} from '@angular/common/http';
import {
  Component,
  DestroyRef,
  computed,
  effect,
  inject,
  signal,
  untracked,
} from '@angular/core';
import {takeUntilDestroyed, toSignal} from '@angular/core/rxjs-interop';
import {FormsModule} from '@angular/forms';
import {ActivatedRoute, RouterLink} from '@angular/router';
import {firstValueFrom, timeout} from 'rxjs';
import {AuthService} from '../../core/auth/auth.service';
import {uuid} from '../teams/team.service';

interface Skill {
  id: string;
  name: string;
  revision: number;
}
interface Version {
  revision: number;
  instructions: string;
}
interface Assignment {
  skillId: string;
  name: string;
  revision: number;
}

@Component({
  selector: 'app-skills-page',
  imports: [FormsModule, RouterLink],
  templateUrl: './skills-page.component.html',
  styleUrl: '../memory/memory-page.component.css',
})
export class SkillsPageComponent {
  private readonly http = inject(HttpClient);
  private readonly destroy = inject(DestroyRef);
  private readonly auth = inject(AuthService);
  private readonly params = toSignal(inject(ActivatedRoute).paramMap);
  readonly org = computed(() => this.params()?.get('id') ?? '');
  readonly catalog = signal<Skill[] | null>(null);
  readonly skillCursor = signal<string | null>(null);
  readonly selected = signal<Skill | null>(null);
  readonly versions = signal<Version[]>([]);
  readonly versionCursor = signal<number | null>(null);
  readonly version = signal<Version | null>(null);
  readonly agentId = signal('');
  readonly loadedAgent = signal('');
  readonly assignments = signal<Assignment[]>([]);
  readonly assignedRevision = computed(
    () =>
      this.assignments().find(item => item.skillId === this.selected()?.id)
        ?.revision ?? 0,
  );
  readonly busy = signal(false);
  readonly error = signal('');
  readonly notice = signal('');
  private generation = 0;
  name = '';
  instructions = '';

  constructor() {
    effect(() => {
      const org = this.org();
      const account = this.auth.user()?.id;
      untracked(() => {
        this.clear();
        if (org && account) void this.load();
      });
    });
  }

  private clear() {
    this.generation++;
    this.catalog.set(null);
    this.skillCursor.set(null);
    this.loadedAgent.set('');
    this.assignments.set([]);
    this.agentId.set('');
    this.newSkill();
    this.busy.set(false);
    this.error.set('');
    this.notice.set('');
  }

  newSkill() {
    this.selected.set(null);
    this.versions.set([]);
    this.versionCursor.set(null);
    this.version.set(null);
    this.name = '';
    this.instructions = '';
  }

  load(more = false) {
    return this.run(async (base, active) => {
      const cursor = more ? this.skillCursor() : null;
      const data = await this.request<Skill[]>(
        'GET',
        base,
        undefined,
        cursor ? {after: cursor} : {},
      );
      if (!active()) return;
      this.catalog.set(more ? [...(this.catalog() ?? []), ...data] : data);
      this.skillCursor.set(data.length === 50 ? data.at(-1)!.id : null);
    });
  }

  open(skill: Skill, more = false) {
    return this.run(async (base, active) =>
      this.readVersions(base, active, skill, more),
    );
  }

  private async readVersions(
    base: string,
    active: () => boolean,
    skill: Skill,
    more = false,
  ) {
    const before = more ? this.versionCursor() : null;
    const versions = await this.request<Version[]>(
      'GET',
      `${base}/${skill.id}/versions`,
      undefined,
      before === null ? {} : {before},
    );
    if (!active()) return;
    this.versions.set(more ? [...this.versions(), ...versions] : versions);
    this.versionCursor.set(
      versions.length === 20 ? versions.at(-1)!.revision : null,
    );
    if (!more) {
      const latest = versions[0];
      if (!latest) throw new Error('Missing Skill version');
      const refreshed = {...skill, revision: latest.revision};
      this.selected.set(refreshed);
      this.version.set(latest);
      this.instructions = latest.instructions;
      this.catalog.update(
        items =>
          items?.map(item => (item.id === skill.id ? refreshed : item)) ?? null,
      );
    }
  }

  save() {
    const instructions = this.instructions;
    const name = this.name.trim();
    const selected = this.selected();
    if (!instructions.trim() || (!selected && !name)) return;
    return this.run(async (base, active) => {
      if (selected) {
        const version = await this.request<Version>(
          'POST',
          `${base}/${selected.id}/versions`,
          {expectedRevision: selected.revision, instructions},
          {},
          active,
        );
        if (!active()) return;
        await this.readVersions(base, active, {
          ...selected,
          revision: version.revision,
        });
        if (active()) this.notice.set('Đã lưu phiên bản Skill mới.');
      } else {
        const skill = await this.request<Skill>(
          'POST',
          base,
          {name, instructions},
          {},
          active,
        );
        if (!active()) return;
        await this.readVersions(base, active, skill);
        if (active())
          this.notice.set('Đã tạo Skill. Tải lại để cập nhật danh mục.');
      }
    });
  }

  changeAgent(value: string) {
    this.agentId.set(value);
    this.loadedAgent.set('');
    this.assignments.set([]);
  }

  loadAgent() {
    const agent = this.agentId().trim();
    if (!uuid(agent)) {
      this.error.set('Nhập ID Agent hợp lệ.');
      return;
    }
    this.loadedAgent.set('');
    return this.run(async (base, active) =>
      this.readAssignments(base, active, agent),
    );
  }

  private async readAssignments(
    base: string,
    active: () => boolean,
    agent: string,
  ) {
    const items = await this.request<Assignment[]>(
      'GET',
      `${base}/agents/${agent}`,
    );
    if (!active()) return;
    this.assignments.set(items);
    this.loadedAgent.set(agent);
  }

  bind(remove = false) {
    const agent = this.loadedAgent();
    const selected = this.selected();
    const version = this.version();
    const expectedRevision = this.assignedRevision();
    if (
      !agent ||
      !selected ||
      (!remove && !version) ||
      (remove && !expectedRevision)
    )
      return;
    return this.run(async (base, active) => {
      this.loadedAgent.set('');
      const path = `${base}/agents/${agent}/${selected.id}`;
      if (remove) {
        await this.request(
          'DELETE',
          path,
          undefined,
          {expectedRevision},
          active,
        );
      } else {
        await this.request(
          'PUT',
          path,
          {expectedRevision, revision: version!.revision},
          {},
          active,
        );
      }
      if (active()) await this.readAssignments(base, active, agent);
      if (active())
        this.notice.set(
          remove
            ? 'Đã gỡ Skill khỏi Agent.'
            : 'Đã gán phiên bản Skill cho Agent.',
        );
    });
  }

  private async request<T>(
    method: string,
    path: string,
    body?: unknown,
    params: Record<string, string | number> = {},
    active = () => true,
  ): Promise<T> {
    let headers: Record<string, string> = {};
    if (method !== 'GET') {
      const {data} = await firstValueFrom(
        this.http
          .get<{data: {token: string; headerName: string}}>('/api/v1/auth/csrf')
          .pipe(timeout(15000), takeUntilDestroyed(this.destroy)),
      );
      if (!active()) throw new Error('Scope changed');
      if (data.headerName !== 'X-CSRF-TOKEN' || !data.token)
        throw new Error('Invalid CSRF token');
      headers = {'X-CSRF-TOKEN': data.token};
    }
    const result = await firstValueFrom(
      this.http
        .request<{data: T}>(method, path, {body, params, headers})
        .pipe(timeout(15000), takeUntilDestroyed(this.destroy)),
    );
    return result?.data as T;
  }

  private async run(
    action: (base: string, active: () => boolean) => Promise<void>,
  ) {
    const org = this.org();
    const account = this.auth.user()?.id;
    if (!uuid(org) || !account || this.busy()) return;
    const generation = this.generation;
    const active = () =>
      !this.destroy.destroyed &&
      this.generation === generation &&
      this.org() === org &&
      this.auth.user()?.id === account;
    this.busy.set(true);
    this.error.set('');
    this.notice.set('');
    try {
      await action(`/api/v1/organizations/${org}/skills`, active);
    } catch (error) {
      if (!active()) return;
      const status = error instanceof HttpErrorResponse ? error.status : 0;
      if (status === 401 || status === 403) this.clear();
      this.error.set(
        status === 401 || status === 403
          ? 'Cần quyền quản trị workspace.'
          : status === 404
            ? 'Không tìm thấy Skill hoặc Agent, hoặc tính năng chưa được bật.'
            : status === 409
              ? 'Dữ liệu đã thay đổi hoặc Agent đạt giới hạn 50 Skill. Tải lại trước khi thử lại.'
              : 'Không thể hoàn tất yêu cầu. Kiểm tra dữ liệu đã lưu trước khi thử lại.',
      );
    } finally {
      if (active()) this.busy.set(false);
    }
  }
}
