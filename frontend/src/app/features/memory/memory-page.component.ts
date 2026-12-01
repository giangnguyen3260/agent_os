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

const SCOPE_LABELS = {
  ORGANIZATION: 'Tổ chức',
  TEAM: 'Đội',
  MISSION: 'Mission',
  TASK: 'Task',
  AGENT: 'Agent',
};
type Scope = keyof typeof SCOPE_LABELS;
type ScopeId = 'teamId' | 'missionId' | 'taskId' | 'agentId';
const SCOPE_IDS: Record<Scope, ScopeId[]> = {
  ORGANIZATION: [],
  TEAM: ['teamId'],
  MISSION: ['teamId', 'missionId'],
  TASK: ['teamId', 'missionId', 'taskId'],
  AGENT: ['teamId', 'agentId'],
};
const ID_LABELS: Record<ScopeId, string> = {
  teamId: 'Đội',
  missionId: 'Mission',
  taskId: 'Task',
  agentId: 'Agent',
};
const PAGE_SIZE = 50;
const CONTENT_LIMIT = 8000;

interface MemoryVersion {
  revision: number;
  content: string;
  actorId: string;
}

interface MemoryEntry {
  id: string;
  scope: Scope;
  revision: number;
  archived: boolean;
  content: string;
  teamId: string | null;
  missionId: string | null;
  taskId: string | null;
  agentId: string | null;
}

interface RetentionPolicy {
  archivedDays: number | null;
  revision: number;
  cleanupEnabled: boolean;
}

interface Response<T> {
  data: T;
}

@Component({
  selector: 'app-memory-page',
  imports: [FormsModule, RouterLink],
  templateUrl: './memory-page.component.html',
  styleUrl: './memory-page.component.css',
})
export class MemoryPageComponent {
  private readonly http = inject(HttpClient);
  private readonly auth = inject(AuthService);
  private readonly destroy = inject(DestroyRef);
  private readonly params = toSignal(inject(ActivatedRoute).paramMap);
  readonly organizationId = computed(() => this.params()?.get('id') ?? '');
  private readonly account = computed(() => this.auth.user()?.id);
  readonly scopeLabels = SCOPE_LABELS;
  readonly scopes = Object.keys(SCOPE_LABELS) as Scope[];
  readonly scopeIds = SCOPE_IDS;
  readonly idLabels = ID_LABELS;
  readonly contentLimit = CONTENT_LIMIT;
  readonly filter = signal<Scope | ''>('');
  readonly entries = signal<MemoryEntry[]>([]);
  readonly entryCursor = signal<string | null>(null);
  readonly entry = signal<MemoryEntry | null>(null);
  readonly versions = signal<MemoryVersion[]>([]);
  readonly versionCursor = signal<number | null>(null);
  readonly historyLoaded = signal(false);
  readonly available = signal(false);
  readonly busy = signal(false);
  readonly error = signal('');
  readonly notice = signal('');
  readonly needsRefresh = signal(false);
  readonly archiveConfirmed = signal(false);
  readonly createScope = signal<Scope>('ORGANIZATION');
  readonly createIds = signal<Partial<Record<ScopeId, string>>>({});
  readonly createContent = signal('');
  readonly editContent = signal('');
  readonly lookupId = signal('');
  readonly policy = signal<RetentionPolicy | null>(null);
  readonly retentionDays = signal<number | null>(null);
  readonly retentionConfirmed = signal(false);
  readonly validId = uuid;
  private workspaceVersion = 0;

  constructor() {
    effect(() => {
      const organization = this.organizationId();
      const account = this.account();
      untracked(() => {
        this.workspaceVersion++;
        this.clearWorkspace();
        if (account && uuid(organization)) void this.list();
      });
    });
  }

  private clearWorkspace() {
    this.available.set(false);
    this.busy.set(false);
    this.filter.set('');
    this.entries.set([]);
    this.entryCursor.set(null);
    this.clearDetail();
    this.createScope.set('ORGANIZATION');
    this.createIds.set({});
    this.createContent.set('');
    this.lookupId.set('');
    this.setPolicy(null);
    this.needsRefresh.set(false);
    this.error.set('');
    this.notice.set('');
  }

  private clearDetail() {
    this.entry.set(null);
    this.editContent.set('');
    this.archiveConfirmed.set(false);
    this.versions.set([]);
    this.versionCursor.set(null);
    this.historyLoaded.set(false);
  }

  private setDetail(entry: MemoryEntry) {
    this.clearDetail();
    this.entry.set(entry);
    this.editContent.set(entry.content);
  }

  private async run(
    action: (base: string, active: () => boolean) => Promise<void>,
    listRequest = false,
  ) {
    const organization = this.organizationId();
    const account = this.account();
    if (this.busy() || !account || !uuid(organization)) return;
    const version = this.workspaceVersion;
    const active = () =>
      version === this.workspaceVersion &&
      !this.destroy.destroyed &&
      organization === this.organizationId() &&
      account === this.account();
    this.busy.set(true);
    this.error.set('');
    this.notice.set('');
    try {
      await action(`/api/v1/organizations/${organization}/memory`, active);
    } catch (error) {
      if (!active()) return;
      const status =
        error instanceof HttpErrorResponse ? error.status : undefined;
      if (status === 401 || status === 403 || (listRequest && status === 404)) {
        this.clearWorkspace();
        this.error.set(
          status === 404
            ? 'Memory chưa được bật hoặc không khả dụng trong workspace này.'
            : 'Bạn cần quyền quản trị viên để quản lý Memory.',
        );
      } else if (status === 409) {
        this.needsRefresh.set(true);
        this.error.set(
          'Bản ghi đã thay đổi. Tải lại bản mới nhất trước khi tiếp tục.',
        );
      } else if (status === 400 || status === 422) {
        this.error.set(
          'Dữ liệu chưa hợp lệ. Kiểm tra nội dung và các ID thuộc đúng phạm vi.',
        );
      } else if (status === 404) {
        this.error.set(
          'Không tìm thấy bản ghi hoặc đối tượng thuộc phạm vi đã chọn.',
        );
      } else {
        this.error.set('Không thể hoàn tất yêu cầu. Vui lòng thử lại.');
      }
    } finally {
      if (active()) this.busy.set(false);
    }
  }

  private request<T>(
    method: string,
    url: string,
    options: {
      params?: Record<string, string | number>;
      headers?: Record<string, string>;
      body?: unknown;
    } = {},
  ) {
    return firstValueFrom(
      this.http
        .request<Response<T>>(method, url, options)
        .pipe(timeout(15000), takeUntilDestroyed(this.destroy)),
    );
  }

  list(more = false, filter = this.filter()) {
    return this.run(async (base, active) => {
      const params: Record<string, string> = {};
      if (filter !== this.filter()) {
        this.filter.set(filter);
        this.entries.set([]);
        this.entryCursor.set(null);
      }
      const cursor = this.entryCursor();
      if (filter) params['scope'] = filter;
      if (more && cursor) params['after'] = cursor;
      const {data} = await this.request<MemoryEntry[]>('GET', base, {params});
      if (!active()) return;
      this.entries.set(more ? [...this.entries(), ...data] : data);
      this.entryCursor.set(
        data.length === PAGE_SIZE ? data[PAGE_SIZE - 1].id : null,
      );
      this.available.set(true);
      if (!more && !this.entry()) this.needsRefresh.set(false);
    }, true);
  }

  open(id: string) {
    if (!uuid(id)) return;
    return this.run(async (base, active) => {
      const {data} = await this.request<MemoryEntry>('GET', `${base}/${id}`);
      if (!active()) return;
      this.setDetail(data);
      this.updateList(data);
      this.needsRefresh.set(false);
    });
  }

  history(more = false) {
    const entry = this.entry();
    if (!entry) return;
    return this.run(async (base, active) => {
      const cursor = this.versionCursor();
      const params = more && cursor !== null ? {before: cursor} : undefined;
      const {data} = await this.request<MemoryVersion[]>(
        'GET',
        `${base}/${entry.id}/versions`,
        {params},
      );
      if (!active()) return;
      this.versions.set(more ? [...this.versions(), ...data] : data);
      this.versionCursor.set(
        data.length === PAGE_SIZE ? data[PAGE_SIZE - 1].revision : null,
      );
      this.historyLoaded.set(true);
    });
  }

  changeCreateScope(scope: Scope) {
    this.createScope.set(scope);
    this.createIds.set({});
  }

  setCreateId(field: ScopeId, value: string) {
    this.createIds.update(ids => ({...ids, [field]: value}));
  }

  validContent(content: string) {
    return content.trim().length > 0 && content.length <= CONTENT_LIMIT;
  }

  canCreate() {
    return (
      this.validContent(this.createContent()) &&
      SCOPE_IDS[this.createScope()].every(field =>
        uuid(this.createIds()[field]?.trim() ?? ''),
      )
    );
  }

  create() {
    if (!this.canCreate() || this.needsRefresh()) return;
    const scope = this.createScope();
    const ids = Object.fromEntries(
      SCOPE_IDS[scope].map(field => [field, this.createIds()[field]?.trim()]),
    );
    return this.mutate('POST', {scope, ...ids, content: this.createContent()});
  }

  edit() {
    const entry = this.entry();
    if (
      !entry ||
      entry.archived ||
      !this.validContent(this.editContent()) ||
      this.editContent() === entry.content
    )
      return;
    return this.mutate(
      'PATCH',
      {expectedRevision: entry.revision, content: this.editContent()},
      entry,
    );
  }

  archive() {
    const entry = this.entry();
    if (!entry || entry.archived || !this.archiveConfirmed()) return;
    return this.mutate('DELETE', undefined, entry);
  }

  private setPolicy(policy: RetentionPolicy | null) {
    this.policy.set(policy);
    this.retentionDays.set(policy?.archivedDays ?? null);
    this.retentionConfirmed.set(false);
  }

  changeRetentionDays(days: number | null) {
    this.retentionDays.set(days);
    this.retentionConfirmed.set(false);
  }

  canSaveRetention() {
    const policy = this.policy();
    const days = this.retentionDays();
    return (
      !!policy &&
      days !== policy.archivedDays &&
      (days === null ||
        (Number.isInteger(days) &&
          days >= 1 &&
          days <= 3650 &&
          this.retentionConfirmed()))
    );
  }

  loadRetention() {
    return this.run(async (base, active) => {
      this.setPolicy(null);
      const {data} = await this.request<RetentionPolicy>(
        'GET',
        `${base}/retention`,
      );
      if (active()) this.setPolicy(data);
    });
  }

  saveRetention() {
    const policy = this.policy();
    if (!policy || !this.canSaveRetention()) return;
    const archivedDays = this.retentionDays();
    return this.run(async (base, active) => {
      const headers = await this.csrfHeaders();
      if (!active()) return;
      try {
        const {data} = await this.request<RetentionPolicy>(
          'PATCH',
          `${base}/retention`,
          {
            body: {archivedDays, expectedRevision: policy.revision},
            headers,
          },
        );
        if (active()) {
          this.setPolicy(data);
          this.notice.set('Đã lưu chính sách lưu giữ.');
        }
      } catch (error) {
        if (!active()) return;
        if (
          error instanceof HttpErrorResponse &&
          [401, 403].includes(error.status)
        )
          throw error;
        this.setPolicy(null);
        this.error.set(
          'Không xác nhận được chính sách vừa lưu. Tải lại chính sách trước khi thử lại.',
        );
      }
    });
  }

  private async csrfHeaders() {
    const {data: csrf} = await this.request<{
      headerName: string;
      token: string;
    }>('GET', '/api/v1/auth/csrf');
    if (
      csrf.headerName !== 'X-CSRF-TOKEN' ||
      !csrf.token ||
      csrf.token.length > 4096 ||
      /[\r\n]/.test(csrf.token)
    )
      throw new Error('Invalid CSRF token');
    return {[csrf.headerName]: csrf.token};
  }

  private updateList(entry: MemoryEntry) {
    this.entries.update(entries =>
      entry.archived
        ? entries.filter(item => item.id !== entry.id)
        : entries.map(item => (item.id === entry.id ? entry : item)),
    );
  }

  private mutate(
    method: 'POST' | 'PATCH' | 'DELETE',
    body: unknown,
    entry?: MemoryEntry,
  ) {
    if (this.needsRefresh() || !this.available()) return;
    return this.run(async (base, active) => {
      const headers = await this.csrfHeaders();
      if (!active()) return;
      try {
        const {data} = await this.request<MemoryEntry>(
          method,
          entry ? `${base}/${entry.id}` : base,
          {
            body,
            params:
              method === 'DELETE' && entry
                ? {expectedRevision: entry.revision}
                : undefined,
            headers,
          },
        );
        if (!active()) return;
        this.updateList(data);
        this.setDetail(data);
        if (method === 'POST') {
          this.createContent.set('');
          this.createIds.set({});
        }
        this.notice.set(
          method === 'POST'
            ? 'Đã tạo bản ghi. Tải lại danh sách để cập nhật bộ lọc.'
            : method === 'PATCH'
              ? 'Đã lưu phiên bản mới.'
              : 'Đã lưu trữ bản ghi.',
        );
      } catch (error) {
        if (!active()) return;
        if (
          error instanceof HttpErrorResponse &&
          [400, 401, 403, 404, 409, 422].includes(error.status)
        )
          throw error;
        this.needsRefresh.set(true);
        if (method === 'POST') {
          this.clearDetail();
          this.createContent.set('');
          this.error.set(
            'Chưa xác định bản ghi đã được tạo hay chưa. Tải lại danh sách và kiểm tra trước khi tạo lại.',
          );
        } else {
          this.archiveConfirmed.set(false);
          this.error.set(
            'Chưa xác định kết quả. Tải lại bản ghi để kiểm tra phiên bản hiện tại.',
          );
        }
      }
    });
  }
}
