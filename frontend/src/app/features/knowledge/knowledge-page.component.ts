import {HttpClient, HttpErrorResponse} from '@angular/common/http';
import {
  Component,
  DestroyRef,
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

type Format = 'TEXT' | 'MARKDOWN';
interface Draft {
  title: string;
  format: Format;
  content: string;
}
interface Version extends Draft {
  revision: number;
  actorId: string;
  createdAt: string;
}
interface Document {
  id: string;
  archived: boolean;
  version: Version;
}
interface Summary {
  id: string;
  title: string;
  revision: number;
  format: Format;
}
interface Assignment {
  teamId: string;
  missionId: string;
  missionTitle: string;
}
interface RepositoryFile {
  repository: string;
  commit: string;
  path: string;
  url: string;
}
interface RepositoryTree {
  files: {path: string; url: string | null}[];
  limited: boolean;
}
interface SourceSync {
  enabled: boolean;
  url: string | null;
  status: 'ACTIVE' | 'ERROR' | 'PAUSED' | null;
}
const emptyDraft = (): Draft => ({title: '', format: 'TEXT', content: ''});

@Component({
  selector: 'app-knowledge-page',
  imports: [FormsModule, RouterLink],
  templateUrl: './knowledge-page.component.html',
  styleUrl: '../memory/memory-page.component.css',
})
export class KnowledgePageComponent {
  private readonly http = inject(HttpClient);
  private readonly destroy = inject(DestroyRef);
  private readonly auth = inject(AuthService);
  private readonly params = toSignal(inject(ActivatedRoute).paramMap);
  readonly org = () => this.params()?.get('id') ?? '';
  readonly available = signal(false);
  readonly busy = signal(false);
  readonly error = signal('');
  readonly notice = signal('');
  readonly search = signal('');
  readonly includeContent = signal(false);
  readonly archived = signal(false);
  readonly documents = signal<Summary[]>([]);
  readonly cursor = signal<string | null>(null);
  readonly selected = signal<Document | null>(null);
  readonly editor = signal(false);
  readonly draft = signal<Draft>(emptyDraft());
  readonly confirmed = signal(false);
  readonly uncertain = signal(false);
  readonly versions = signal<Version[]>([]);
  readonly historyCursor = signal<number | null>(null);
  readonly assignments = signal<Assignment[] | null>(null);
  readonly assignmentTeam = signal('');
  readonly sourceUrl = signal('');
  readonly sourceSync = signal<SourceSync | null>(null);
  readonly syncUrl = signal('');
  readonly repositoryFiles = signal<RepositoryFile[] | null>(null);
  readonly repositoryUrl = signal('');
  readonly repositorySearch = signal('');
  readonly repositoryTree = signal<RepositoryTree | null>(null);
  readonly assignmentMission = signal('');
  readonly validId = uuid;
  private searchApplied = '';
  private includeContentApplied = false;
  private generation = 0;

  constructor() {
    effect(() => {
      const org = this.org();
      const account = this.auth.user()?.id;
      untracked(() => {
        this.generation++;
        this.clear();
        if (account && uuid(org)) void this.load();
      });
    });
  }

  private clear() {
    this.available.set(false);
    this.busy.set(false);
    this.error.set('');
    this.notice.set('');
    this.search.set('');
    this.searchApplied = '';
    this.includeContent.set(false);
    this.includeContentApplied = false;
    this.archived.set(false);
    this.documents.set([]);
    this.cursor.set(null);
    this.select(null);
    this.editor.set(false);
  }

  private select(document: Document | null) {
    this.selected.set(document);
    this.editor.set(true);
    const version = document?.version;
    this.draft.set(
      version
        ? {
            title: version.title,
            format: version.format,
            content: version.content,
          }
        : emptyDraft(),
    );
    this.versions.set([]);
    this.historyCursor.set(null);
    this.assignments.set(null);
    this.assignmentTeam.set('');
    this.sourceUrl.set('');
    this.sourceSync.set(null);
    this.syncUrl.set('');
    this.repositoryFiles.set(null);
    this.repositoryUrl.set('');
    this.repositorySearch.set('');
    this.repositoryTree.set(null);
    this.assignmentMission.set('');
    this.uncertain.set(false);
    this.confirmed.set(false);
  }

  createDraft() {
    this.select(null);
  }

  setField<K extends keyof Draft>(key: K, value: Draft[K]) {
    this.draft.update(draft => ({...draft, [key]: value}));
  }

  private request<T>(
    method: string,
    path: string,
    options: {
      params?: Record<string, string | number | boolean>;
      headers?: Record<string, string>;
      body?: unknown;
    } = {},
  ) {
    return firstValueFrom(
      this.http
        .request<{data: T}>(method, path, options)
        .pipe(timeout(15000), takeUntilDestroyed(this.destroy)),
    );
  }

  private async run(
    action: (base: string, active: () => boolean) => Promise<void>,
    listing = false,
  ) {
    const org = this.org(),
      account = this.auth.user()?.id,
      generation = this.generation;
    if (this.busy() || !account || !uuid(org)) return;
    const active = () =>
      !this.destroy.destroyed &&
      this.generation === generation &&
      this.org() === org &&
      this.auth.user()?.id === account;
    this.busy.set(true);
    this.error.set('');
    this.notice.set('');
    try {
      await action(`/api/v1/organizations/${org}/knowledge/documents`, active);
    } catch (error) {
      if (!active()) return;
      const status = error instanceof HttpErrorResponse ? error.status : 0;
      if (status === 401 || status === 403 || (listing && status === 404)) {
        this.clear();
        this.error.set(
          status === 404
            ? 'Kho tài liệu chưa được bật hoặc không khả dụng.'
            : 'Bạn cần quyền quản trị viên để mở kho tài liệu.',
        );
      } else {
        this.error.set(
          status === 404
            ? 'Không tìm thấy tài liệu.'
            : status === 400
              ? 'Thông tin tài liệu chưa hợp lệ.'
              : 'Không thể hoàn tất yêu cầu. Vui lòng thử lại.',
        );
      }
    } finally {
      if (active()) this.busy.set(false);
    }
  }

  load(more = false, archived = this.archived()) {
    return this.run(async (base, active) => {
      const query = more ? this.searchApplied : this.search().trim();
      const includeContent = more
        ? this.includeContentApplied
        : this.includeContent();
      const after = more ? this.cursor() : null;
      const {data} = await this.request<Summary[]>('GET', base, {
        params: {archived, query, includeContent, ...(after ? {after} : {})},
      });
      if (!active()) return;
      this.archived.set(archived);
      this.searchApplied = query;
      this.includeContentApplied = includeContent;
      this.documents.set(more ? [...this.documents(), ...data] : data);
      this.cursor.set(data.length === 50 ? data.at(-1)!.id : null);
      this.available.set(true);
      if (!more && this.uncertain() && !this.selected()) {
        this.select(null);
        this.editor.set(false);
      }
    }, true);
  }

  open(id: string) {
    if (!uuid(id)) return;
    return this.run(async (base, active) => {
      const {data} = await this.request<Document>('GET', `${base}/${id}`);
      if (active()) this.select(data);
    });
  }

  download(version: Version) {
    const document = this.selected();
    if (!document) return;
    return this.run(async (base, active) => {
      const blob = await firstValueFrom(
        this.http
          .get(`${base}/${document.id}/versions/${version.revision}/download`, {
            responseType: 'blob',
          })
          .pipe(timeout(15000), takeUntilDestroyed(this.destroy)),
      );
      if (!active()) return;
      const url = URL.createObjectURL(blob);
      const link = window.document.createElement('a');
      const extension = version.format === 'MARKDOWN' ? 'md' : 'txt';
      link.href = url;
      link.download = `knowledge-${document.id}-v${version.revision}.${extension}`;
      try {
        link.click();
      } finally {
        // Give the browser time to consume the attachment, including on WebKit.
        window.setTimeout(() => URL.revokeObjectURL(url), 30000);
      }
    });
  }

  history(more = false) {
    const document = this.selected();
    if (!document) return;
    return this.run(async (base, active) => {
      const before = more ? this.historyCursor() : null;
      const {data} = await this.request<Version[]>(
        'GET',
        `${base}/${document.id}/versions`,
        {
          params: before ? {before} : {},
        },
      );
      if (!active()) return;
      this.versions.set(more ? [...this.versions(), ...data] : data);
      this.historyCursor.set(data.length === 10 ? data.at(-1)!.revision : null);
    });
  }

  loadSourceSync() {
    const document = this.selected();
    if (!document) return;
    return this.run(async (base, active) => {
      const {data} = await this.request<SourceSync>(
        'GET',
        `${base}/${document.id}/source-sync`,
      );
      if (!active()) return;
      this.sourceSync.set(data);
      this.syncUrl.set(data.url ?? '');
    });
  }

  configureSourceSync(enable: boolean) {
    const document = this.selected();
    const url = this.syncUrl().trim();
    if (
      !document ||
      (enable && (!url || !this.sourceSync()?.enabled || document.archived))
    )
      return;
    return this.run(async (base, active) => {
      const headers = await this.csrfHeaders();
      if (!active()) return;
      try {
        const {data} = await this.request<SourceSync>(
          enable ? 'PUT' : 'DELETE',
          `${base}/${document.id}/source-sync`,
          {
            headers,
            params: {expectedRevision: document.version.revision},
            body: enable ? {url} : undefined,
          },
        );
        if (!active()) return;
        this.sourceSync.set(data);
        this.syncUrl.set(data.url ?? '');
        this.notice.set(
          enable ? 'Đã bật đồng bộ nguồn.' : 'Đã tắt đồng bộ nguồn.',
        );
      } catch (error) {
        if (!active()) return;
        const status = error instanceof HttpErrorResponse ? error.status : 0;
        if (status === 401 || status === 403) throw error;
        this.sourceSync.set(null);
        this.error.set(
          status === 409
            ? 'Tài liệu đã đổi phiên bản. Tải lại tài liệu trước khi thay đổi đồng bộ.'
            : status === 400
              ? 'URL cần khớp với một nguồn đã được cấu hình.'
              : 'Không xác nhận được trạng thái đồng bộ. Tải lại cấu hình để kiểm tra.',
        );
      }
    });
  }

  loadRepositoryFiles() {
    return this.run(async (base, active) => {
      const {data} = await this.request<RepositoryFile[]>(
        'GET',
        `${base}/repository-files`,
      );
      if (!active()) return;
      this.repositoryFiles.set(data);
      this.selectRepositoryFile('');
      this.repositorySearch.set('');
    });
  }

  selectRepositoryFile(url: string) {
    this.repositoryUrl.set(url);
    this.repositoryTree.set(null);
  }

  browseRepositoryTree() {
    const selection = this.repositoryFiles()?.find(
      file => file.url === this.repositoryUrl(),
    );
    if (!selection) return;
    this.repositoryTree.set(null);
    return this.run(async (base, active) => {
      const {data} = await this.request<RepositoryTree>(
        'GET',
        `${base}/repository-tree`,
        {
          params: {repository: selection.repository, commit: selection.commit},
        },
      );
      if (active()) this.repositoryTree.set(data);
    });
  }

  matchingRepositoryFiles() {
    const search = this.repositorySearch().trim().toLowerCase();
    return (this.repositoryFiles() ?? []).filter(file =>
      `${file.repository}/${file.path} ${file.commit}`
        .toLowerCase()
        .includes(search),
    );
  }

  importUrl(requested = this.sourceUrl()) {
    const url = requested.trim();
    if (!url || this.selected()?.archived) return;
    return this.run(async (base, active) => {
      const headers = await this.csrfHeaders();
      if (!active()) return;
      try {
        const {data} = await this.request<Draft>(
          'POST',
          `${base}/url-preview`,
          {
            body: {url},
            headers,
          },
        );
        if (!active()) return;
        this.draft.update(draft => ({
          ...data,
          title: draft.title || data.title,
        }));
        this.notice.set('Đã nạp nội dung từ URL. Xem lại rồi lưu tài liệu.');
      } catch (error) {
        if (!active()) return;
        const status = error instanceof HttpErrorResponse ? error.status : 0;
        if (status === 401 || status === 403) throw error;
        this.error.set(
          status === 503
            ? 'Máy chủ chưa cấu hình nguồn URL cho phép.'
            : status === 400
              ? 'URL cần khớp với một nguồn HTTPS đã được cấu hình.'
              : 'Không thể đọc văn bản UTF-8 từ nguồn này.',
        );
      }
    });
  }

  importFile(file: File) {
    return this.run(async (_base, active) => {
      const format = /\.(?:md|markdown)$/i.test(file.name)
        ? 'MARKDOWN'
        : 'TEXT';
      if (!/\.(?:txt|md|markdown)$/i.test(file.name) || file.size > 96003) {
        this.error.set(
          'Chọn tệp .txt, .md hoặc .markdown dung lượng tối đa 96 KB.',
        );
        return;
      }
      try {
        const content = new TextDecoder('utf-8', {fatal: true}).decode(
          await file.arrayBuffer(),
        );
        if (!active()) return;
        if (
          !content.trim() ||
          content.includes('\0') ||
          content.length > 32000
        ) {
          this.error.set('Tệp cần có nội dung văn bản từ 1 đến 32.000 ký tự.');
          return;
        }
        this.draft.update(draft => ({
          title: draft.title || file.name.replace(/\.[^.]+$/, '').slice(0, 200),
          format,
          content,
        }));
      } catch {
        if (active()) this.error.set('Không đọc được tệp dưới dạng UTF-8.');
      }
    });
  }

  canSave() {
    const draft = this.draft(),
      current = this.selected();
    return (
      !current?.archived &&
      !this.uncertain() &&
      !!draft.title.trim() &&
      draft.title.trim().length <= 200 &&
      !!draft.content.trim() &&
      draft.content.length <= 32000 &&
      !draft.content.includes('\0') &&
      (!current ||
        draft.title !== current.version.title ||
        draft.format !== current.version.format ||
        draft.content !== current.version.content)
    );
  }

  save() {
    if (!this.canSave()) return;
    return this.mutate(this.selected() ? 'PATCH' : 'POST');
  }

  archive() {
    const current = this.selected();
    if (current && !current.archived && this.confirmed() && !this.uncertain())
      void this.mutate('DELETE');
  }

  loadAssignments() {
    const document = this.selected();
    if (!document) return;
    return this.run(async (base, active) => {
      const {data} = await this.request<Assignment[]>(
        'GET',
        `${base}/${document.id}/missions`,
      );
      if (active()) this.assignments.set(data);
    });
  }

  assign() {
    const document = this.selected();
    const team = this.assignmentTeam().trim();
    const mission = this.assignmentMission().trim();
    if (!document || document.archived || !uuid(team) || !uuid(mission)) return;
    return this.changeAssignment('PUT', document.id, team, mission);
  }

  detach(assignment: Assignment) {
    const document = this.selected();
    if (!document) return;
    return this.changeAssignment(
      'DELETE',
      document.id,
      assignment.teamId,
      assignment.missionId,
    );
  }

  private changeAssignment(
    method: 'PUT' | 'DELETE',
    document: string,
    team: string,
    mission: string,
  ) {
    return this.run(async (base, active) => {
      const headers = await this.csrfHeaders();
      if (!active()) return;
      try {
        const {data} = await this.request<Assignment[]>(
          method,
          `${base}/${document}/missions/${mission}`,
          {
            params: {teamId: team},
            headers,
          },
        );
        if (!active()) return;
        this.assignments.set(data);
        this.assignmentTeam.set('');
        this.assignmentMission.set('');
        this.notice.set(
          method === 'PUT'
            ? 'Đã gắn tài liệu vào Mission.'
            : 'Đã gỡ tài liệu khỏi Mission.',
        );
      } catch (error) {
        if (!active()) return;
        const status = error instanceof HttpErrorResponse ? error.status : 0;
        if (status === 401 || status === 403) throw error;
        this.assignments.set(null);
        this.error.set(
          status === 409
            ? 'Tài liệu đã lưu trữ hoặc đã đạt giới hạn liên kết. Hãy tải lại danh sách Mission.'
            : status === 404
              ? 'Không tìm thấy tài liệu hoặc Mission thuộc Team này.'
              : 'Chưa xác nhận được liên kết. Hãy tải lại danh sách Mission.',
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

  stageVersion(version: Version) {
    const document = this.selected();
    if (
      this.busy() ||
      this.uncertain() ||
      !document ||
      document.archived ||
      version.revision >= document.version.revision
    )
      return;
    const {title, format, content} = version;
    this.draft.set({title, format, content});
    this.confirmed.set(false);
    this.error.set('');
    this.notice.set(
      `Đã nạp phiên bản ${version.revision} vào bản nháp. Chọn Lưu phiên bản mới để áp dụng.`,
    );
  }

  private matchesAppliedSearch(version: Version) {
    const query = this.searchApplied.toLowerCase();
    return (
      version.title.toLowerCase().includes(query) ||
      (this.includeContentApplied &&
        version.content.toLowerCase().includes(query))
    );
  }

  unarchive() {
    if (this.selected()?.archived && this.confirmed() && !this.uncertain())
      void this.mutate('POST', true);
  }

  private mutate(method: 'POST' | 'PATCH' | 'DELETE', restoring = false) {
    const document = this.selected();
    const draft = this.draft();
    return this.run(async (base, active) => {
      const headers = await this.csrfHeaders();
      if (!active()) return;
      const expectedRevision = document?.version.revision ?? 0;
      try {
        const {data} = await this.request<Document>(
          method,
          document
            ? `${base}/${document.id}${restoring ? '/restore' : ''}`
            : base,
          {
            headers,
            body:
              method === 'PATCH'
                ? {...draft, expectedRevision}
                : method === 'POST' && !restoring
                  ? draft
                  : undefined,
            params:
              method === 'DELETE' || restoring ? {expectedRevision} : undefined,
          },
        );
        if (!active()) return;
        this.select(data);
        this.documents.update(items =>
          items.flatMap(item =>
            item.id !== data.id
              ? [item]
              : data.archived !== this.archived() ||
                  !this.matchesAppliedSearch(data.version)
                ? []
                : [
                    {
                      id: data.id,
                      title: data.version.title,
                      revision: data.version.revision,
                      format: data.version.format,
                    },
                  ],
          ),
        );
        this.notice.set(
          restoring
            ? 'Đã đưa tài liệu trở lại danh sách đang dùng.'
            : method === 'DELETE'
              ? 'Đã lưu trữ tài liệu.'
              : 'Đã lưu tài liệu. Tải lại danh sách để cập nhật kết quả tìm kiếm.',
        );
      } catch (error) {
        if (!active()) return;
        const status = error instanceof HttpErrorResponse ? error.status : 0;
        if ([400, 401, 403, 404].includes(status)) throw error;
        this.confirmed.set(false);
        this.uncertain.set(true);
        this.error.set(
          status === 409
            ? 'Tài liệu đã thay đổi. Hãy tải lại tài liệu.'
            : document
              ? 'Chưa xác định kết quả. Hãy tải lại tài liệu.'
              : 'Chưa xác định tài liệu đã được tạo. Hãy tải lại danh sách và kiểm tra trước khi tạo lại.',
        );
      }
    });
  }
}
