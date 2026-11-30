import {expect, test} from '@playwright/test';
import {readFile} from 'node:fs/promises';

const org = '77777777-7777-4777-8777-777777777777';
const id = '75000000-0000-4000-8000-000000000003';
const team = '75000000-0000-4000-8000-000000000004';
const mission = '75000000-0000-4000-8000-000000000005';
const commit = 'a'.repeat(40);
const githubFile = `https://raw.githubusercontent.com/example/manual/${commit}/docs/Guide.md`;
const path = `/workspace/${org}/knowledge`;
const base = `/api/v1/organizations/${org}/knowledge/documents`;

async function mock(page) {
  const state = {
    current: null,
    versions: [],
    writes: [],
    denied: false,
    stale: false,
    links: [],
    searchRequests: [],
    assignmentWrites: [],
  };
  await page.route('**/api/v1/**', async route => {
    const request = route.request();
    const url = new URL(request.url());
    const method = request.method();
    const reply = data => route.fulfill({json: {data}});
    if (url.pathname.endsWith('/session')) {
      return reply({
        id: org,
        email: 'admin@example.test',
        displayName: 'Admin',
      });
    }
    if (url.pathname.endsWith('/csrf')) {
      return reply({headerName: 'X-CSRF-TOKEN', token: 'fixture'});
    }
    if (!url.pathname.startsWith(base)) return route.fulfill({status: 404});
    if (state.denied) return route.fulfill({status: 403});
    if (url.pathname.startsWith(`${base}/${id}/missions`)) {
      if (method === 'GET') return reply(state.links);
      expect(request.headers()['x-csrf-token']).toBe('fixture');
      expect(url.searchParams.get('teamId')).toBe(team);
      expect(url.pathname).toBe(`${base}/${id}/missions/${mission}`);
      state.assignmentWrites.push(method);
      state.links =
        method === 'PUT'
          ? [
              {
                teamId: team,
                missionId: mission,
                missionTitle: 'Quy trình bàn giao',
              },
            ]
          : [];
      return reply(state.links);
    }
    if (url.pathname === `${base}/${id}/source-sync`) {
      const settings = state.sync ?? {enabled: true, url: null, status: null};
      if (method === 'GET') return reply(settings);
      expect(request.headers()['x-csrf-token']).toBe('fixture');
      expect(url.searchParams.get('expectedRevision')).toBe('1');
      state.sync =
        method === 'PUT'
          ? {enabled: true, url: request.postDataJSON().url, status: 'ACTIVE'}
          : {enabled: true, url: null, status: null};
      return reply(state.sync);
    }
    if (url.pathname === `${base}/repository-tree`) {
      expect(method).toBe('GET');
      expect(url.searchParams.get('repository')).toBe('example/manual');
      expect(url.searchParams.get('commit')).toBe(commit);
      return reply({
        limited: true,
        files: [
          {path: 'docs/Guide.md', url: githubFile},
          {path: 'README.md', url: null},
        ],
      });
    }
    if (url.pathname === `${base}/repository-files`) {
      expect(method).toBe('GET');
      return reply([
        {
          repository: 'example/manual',
          commit,
          path: 'docs/Guide.md',
          url: githubFile,
        },
      ]);
    }
    if (url.pathname === `${base}/url-preview`) {
      expect(method).toBe('POST');
      expect(request.headers()['x-csrf-token']).toBe('fixture');
      if (
        !['https://docs.example.com/guide.md', githubFile].includes(
          request.postDataJSON().url,
        )
      )
        return route.fulfill({status: 400});
      return reply({
        title: 'guide',
        format: 'MARKDOWN',
        content: '# Reviewed snapshot',
      });
    }
    const current = state.current;
    if (method === 'GET' && url.pathname === base) {
      const query = (url.searchParams.get('query') ?? '').toLowerCase();
      const includeContent = url.searchParams.get('includeContent') === 'true';
      const after = url.searchParams.get('after');
      state.searchRequests.push({query, includeContent, after});
      if (
        !current ||
        current.archived !== (url.searchParams.get('archived') === 'true') ||
        !(
          current.version.title.toLowerCase().includes(query) ||
          (includeContent &&
            current.version.content.toLowerCase().includes(query))
        )
      )
        return reply([]);
      if (state.searchPage && query)
        return reply(after ? [] : state.searchPage);
      const {title, format, revision} = current.version;
      return reply([{id, title, format, revision}]);
    }
    if (method === 'GET' && url.pathname.endsWith('/download')) {
      const revision = Number(url.pathname.split('/').at(-2));
      const version = state.versions.find(item => item.revision === revision);
      return version
        ? route.fulfill({
            contentType: 'text/plain; charset=UTF-8',
            body: version.content,
          })
        : route.fulfill({status: 404});
    }
    if (method === 'GET')
      return reply(
        url.pathname.endsWith('/versions') ? state.versions : current,
      );
    expect(request.headers()['x-csrf-token']).toBe('fixture');
    const body =
      method === 'DELETE' || url.pathname.endsWith('/restore')
        ? null
        : request.postDataJSON();
    state.writes.push({
      method,
      body,
      revision: url.searchParams.get('expectedRevision'),
    });
    if (state.stale) return route.fulfill({status: 409});
    const {title, format, content} = body ?? current.version;
    const version = {
      title,
      format,
      content,
      revision: (current?.version.revision ?? 0) + 1,
      actorId: org,
      createdAt: '2026-11-29T00:00:00Z',
    };
    state.current = {id, archived: method === 'DELETE', version};
    state.versions.unshift(version);
    return reply(state.current);
  });
  return state;
}

test('knowledge documents can import, revise, search and archive literal Markdown', async ({
  page,
}) => {
  const state = await mock(page);
  await page.goto(path);
  await page.getByRole('button', {name: 'Tạo tài liệu', exact: true}).click();
  const loader = page.getByLabel('Nhập nội dung từ tệp UTF-8');
  await loader.setInputFiles({
    name: 'Cẩm nang.md',
    mimeType: 'text/markdown',
    buffer: Buffer.from([0xff]),
  });
  await expect(page.getByRole('alert')).toContainText('UTF-8');
  await loader.setInputFiles({
    name: 'Cẩm nang.md',
    mimeType: 'text/markdown',
    buffer: Buffer.from('# Ghi chú\n<b>Nội dung gốc</b>'),
  });
  await expect(page.getByLabel('Tiêu đề', {exact: true})).toHaveValue(
    'Cẩm nang',
  );
  await expect(page.getByLabel('Định dạng')).toHaveValue('MARKDOWN');
  await page.getByRole('button', {name: 'Lưu tài liệu', exact: true}).click();
  await expect(
    page.getByRole('heading', {name: 'Chi tiết tài liệu'}),
  ).toBeVisible();

  await page.getByLabel('Nội dung', {exact: true}).fill('# Bản sửa');
  await page.getByRole('button', {name: 'Lưu phiên bản mới'}).click();
  await expect(page.getByText('Phiên bản 2', {exact: true})).toBeVisible();
  expect(state.writes[1].body.expectedRevision).toBe(1);
  await page.getByRole('button', {name: 'Xem lịch sử phiên bản'}).click();
  await page.getByText('Phiên bản 1 · Cẩm nang', {exact: true}).click();
  await expect(
    page.getByText('<b>Nội dung gốc</b>', {exact: false}),
  ).toBeVisible();

  await page.getByLabel('Từ khóa tìm tài liệu').fill('Cẩm nang');
  await page.getByRole('button', {name: 'Tìm / tải lại'}).click();
  await expect(
    page.getByRole('button', {name: /Cẩm nang.*MARKDOWN/}),
  ).toBeVisible();
  const archive = page.getByRole('button', {name: 'Lưu trữ', exact: true});
  await expect(archive).toBeDisabled();
  await page.getByLabel('Xác nhận lưu trữ tài liệu').check();
  await archive.click();
  await expect(
    page.getByText('Đã lưu trữ tài liệu.', {exact: true}),
  ).toBeVisible();
  expect(state.writes[2].revision).toBe('2');
  await page.getByRole('button', {name: 'Xem tài liệu đã lưu trữ'}).click();
  await expect(
    page.getByRole('button', {name: /Cẩm nang.*MARKDOWN/}),
  ).toBeVisible();
  expect(
    await page.evaluate(
      () => document.documentElement.scrollWidth <= innerWidth,
    ),
  ).toBe(true);
});

test('knowledge stale edits require a fresh revision and lost access clears editor', async ({
  page,
}) => {
  const state = await mock(page);
  state.current = {
    id,
    archived: false,
    version: {
      title: 'Tài liệu riêng',
      content: 'Nội dung riêng',
      format: 'TEXT',
      revision: 1,
    },
  };
  await page.goto(path);
  await page.getByRole('button', {name: /Tài liệu riêng/}).click();
  state.stale = true;
  await page.getByLabel('Nội dung', {exact: true}).fill('Bản sửa cũ');
  const save = page.getByRole('button', {name: 'Lưu phiên bản mới'});
  await save.click();
  await expect(page.getByRole('alert')).toContainText('Tài liệu đã thay đổi');
  await expect(save).toBeDisabled();
  state.denied = true;
  await page.getByRole('button', {name: 'Tải lại tài liệu'}).click();
  await expect(page.getByRole('alert')).toContainText('quyền quản trị viên');
  await expect(page.getByLabel('Nội dung', {exact: true})).toHaveCount(0);
  await expect(page.getByRole('button', {name: /Tài liệu riêng/})).toHaveCount(
    0,
  );
});

test('knowledge documents can be attached and detached in the Mission section', async ({
  page,
}) => {
  const state = await mock(page);
  state.current = {
    id,
    archived: false,
    version: {
      title: 'Tài liệu bàn giao',
      content: 'Tài liệu tham khảo',
      format: 'TEXT',
      revision: 1,
    },
  };
  await page.goto(path);
  await page.getByRole('button', {name: /Tài liệu bàn giao/}).click();
  await page.getByRole('button', {name: 'Xem Mission đã gắn'}).click();
  const attach = page.getByRole('button', {name: 'Gắn vào Mission'});
  await expect(attach).toBeDisabled();
  await page.getByLabel('ID Team', {exact: true}).fill(team);
  await page.getByLabel('ID Mission', {exact: true}).fill(mission);
  await attach.click();
  await expect(page.getByText('Đã gắn tài liệu vào Mission.')).toBeVisible();
  await page.getByRole('button', {name: 'Gỡ khỏi Quy trình bàn giao'}).click();
  await expect(page.getByText('Chưa gắn Mission.')).toBeVisible();
  expect(state.assignmentWrites).toEqual(['PUT', 'DELETE']);
});

test('approved URL imports into a draft and only saves after review', async ({
  page,
}) => {
  const state = await mock(page);
  await page.goto(path);
  await page.getByRole('button', {name: 'Tạo tài liệu', exact: true}).click();
  const input = page.getByLabel('URL tài liệu');
  const load = page.getByRole('button', {name: 'Nạp nội dung từ URL'});
  await input.fill('https://docs.example.com/unknown.md');
  await load.click();
  await expect(page.getByRole('alert')).toContainText(
    'nguồn HTTPS đã được cấu hình',
  );
  await input.fill('https://docs.example.com/guide.md');
  await load.click();
  await expect(page.getByLabel('Nội dung', {exact: true})).toHaveValue(
    '# Reviewed snapshot',
  );
  expect(state.writes).toHaveLength(0);
  await page.getByRole('button', {name: 'Lưu tài liệu', exact: true}).click();
  await expect(
    page.getByRole('heading', {name: 'Chi tiết tài liệu'}),
  ).toBeVisible();
  expect(state.writes[0].body).toEqual({
    title: 'guide',
    format: 'MARKDOWN',
    content: '# Reviewed snapshot',
  });
});

test('repository catalog filters pinned files and imports the selected draft', async ({
  page,
}) => {
  const state = await mock(page);
  await page.goto(path);
  await page.getByRole('button', {name: 'Tạo tài liệu', exact: true}).click();
  await page
    .getByRole('button', {name: 'Duyệt tệp GitHub đã cấu hình'})
    .click();
  const query = page.getByLabel('Tìm repository hoặc đường dẫn');
  await query.fill('missing');
  await expect(page.getByText('Không tìm thấy tệp phù hợp.')).toBeVisible();
  await query.fill('docs/guide');
  await page.getByLabel('Tệp GitHub', {exact: true}).selectOption(githubFile);
  await page.getByRole('button', {name: 'Đọc cây tệp từ GitHub'}).click();
  await expect(page.getByText('README.md · Chưa được phép nhập')).toBeVisible();
  await expect(
    page.getByText('Danh sách này chỉ hiển thị một phần cây tệp.'),
  ).toBeVisible();
  await page.getByRole('button', {name: 'Nạp docs/Guide.md'}).click();
  await expect(page.getByLabel('Nội dung', {exact: true})).toHaveValue(
    '# Reviewed snapshot',
  );
  expect(state.writes).toHaveLength(0);
});

test('saved knowledge can enable and disable source synchronization', async ({
  page,
}) => {
  const state = await mock(page);
  state.current = {
    id,
    archived: false,
    version: {
      title: 'Hướng dẫn đồng bộ',
      content: 'Nội dung',
      format: 'TEXT',
      revision: 1,
    },
  };
  await page.goto(path);
  await page.getByRole('button', {name: /Hướng dẫn đồng bộ/}).click();
  await page.getByRole('button', {name: 'Xem cấu hình đồng bộ'}).click();
  await page
    .getByLabel('URL đồng bộ')
    .fill('https://docs.example.com/guide.md');
  await page.getByRole('button', {name: 'Bật đồng bộ nguồn'}).click();
  await expect(
    page.getByText('Đang đồng bộ từ https://docs.example.com/guide.md'),
  ).toBeVisible();
  await page.getByRole('button', {name: 'Tắt đồng bộ nguồn'}).click();
  await expect(
    page.getByText('Tài liệu chưa liên kết nguồn đồng bộ.'),
  ).toBeVisible();
});

test('content search scopes the results and keeps the applied query on the next page', async ({
  page,
}) => {
  const state = await mock(page);
  state.current = {
    id,
    archived: false,
    version: {
      title: 'Hướng dẫn vận hành',
      content: 'Mã đối soát KT-2026',
      format: 'TEXT',
      revision: 1,
    },
  };
  await page.goto(path);
  const query = page.getByLabel('Từ khóa tìm tài liệu');
  const includeContent = page.getByLabel('Tìm cả trong nội dung');
  const search = page.getByRole('button', {name: 'Tìm / tải lại'});
  const result = page.getByRole('button', {name: /Hướng dẫn vận hành/});
  await expect(result).toBeVisible();
  await query.fill('kt-2026');
  await search.click();
  await expect(result).toHaveCount(0);

  state.searchPage = Array.from({length: 50}, (_, i) => ({
    id: `75000000-0000-4000-8000-${String(i + 3).padStart(12, '0')}`,
    title: i === 0 ? state.current.version.title : `Tài liệu ${i}`,
    revision: 1,
    format: 'TEXT',
  }));
  await includeContent.check();
  await search.click();
  await expect(result).toBeVisible();
  await query.fill('unsubmitted');
  await includeContent.uncheck();
  await page.getByRole('button', {name: 'Xem thêm tài liệu'}).click();
  await expect(
    page.getByRole('button', {name: 'Xem thêm tài liệu'}),
  ).toHaveCount(0);
  expect(state.searchRequests.at(-1)).toEqual({
    query: 'kt-2026',
    includeContent: true,
    after: state.searchPage.at(-1).id,
  });
});

test('an older knowledge revision can be reviewed and saved as a new revision', async ({
  page,
}) => {
  const state = await mock(page);
  const old = {
    title: 'Hướng dẫn trước đây',
    content: '# Bản gốc',
    format: 'MARKDOWN',
    revision: 1,
    actorId: org,
    createdAt: '2026-11-29T00:00:00Z',
  };
  const current = {
    ...old,
    title: 'Hướng dẫn hiện tại',
    content: 'Nội dung hiện tại',
    format: 'TEXT',
    revision: 2,
  };
  state.current = {id, archived: false, version: current};
  state.versions = [current, old];
  await page.goto(path);
  await page.getByRole('button', {name: /Hướng dẫn hiện tại/}).click();
  await page.getByRole('button', {name: 'Xem lịch sử phiên bản'}).click();
  await page
    .getByText('Phiên bản 1 · Hướng dẫn trước đây', {exact: true})
    .click();
  await page
    .getByRole('button', {name: 'Dùng phiên bản 1 làm bản nháp'})
    .click();
  await expect(page.getByLabel('Tiêu đề', {exact: true})).toHaveValue(
    old.title,
  );
  await expect(page.getByLabel('Định dạng')).toHaveValue('MARKDOWN');
  await expect(page.getByLabel('Nội dung', {exact: true})).toHaveValue(
    old.content,
  );
  expect(state.writes).toHaveLength(0);
  await page.getByRole('button', {name: 'Lưu phiên bản mới'}).click();
  await expect(page.getByText('Phiên bản 3', {exact: true})).toBeVisible();
  expect(state.writes[0].body).toEqual({
    title: old.title,
    format: old.format,
    content: old.content,
    expectedRevision: 2,
  });
  expect(state.versions.map(version => version.revision)).toEqual([3, 2, 1]);
});

test('an archived document requires confirmation before returning to the active list', async ({
  page,
}) => {
  const state = await mock(page);
  state.current = {
    id,
    archived: true,
    version: {
      title: 'Tài liệu cũ',
      content: 'Bản gốc',
      format: 'TEXT',
      revision: 2,
    },
  };
  await page.goto(path);
  await page.getByRole('button', {name: 'Xem tài liệu đã lưu trữ'}).click();
  const file = page.getByRole('button', {name: /Tài liệu cũ/});
  await file.click();
  const restore = page.getByRole('button', {
    name: 'Đưa tài liệu trở lại',
    exact: true,
  });
  await expect(restore).toBeDisabled();
  await page.getByLabel(/Xác nhận đưa tài liệu trở lại/).check();
  await restore.click();
  await expect(
    page.getByText('Đã đưa tài liệu trở lại danh sách đang dùng.'),
  ).toBeVisible();
  await expect(file).toHaveCount(0);
  expect(state.writes).toEqual([{method: 'POST', body: null, revision: '2'}]);
  await page.getByRole('button', {name: 'Xem tài liệu đang dùng'}).click();
  await expect(file).toContainText('Phiên bản 3');
});

test('knowledge downloads current and historical saved versions without persisting edits', async ({
  page,
}) => {
  const state = await mock(page);
  const old = {
    title: 'Tài liệu tải xuống',
    content: '# Bản gốc tiếng Việt\n',
    format: 'MARKDOWN',
    revision: 1,
    actorId: org,
    createdAt: '2026-11-29T00:00:00Z',
  };
  const latest = {
    ...old,
    revision: 2,
    format: 'TEXT',
    content: 'Nội dung đã lưu',
  };
  state.current = {id, archived: false, version: latest};
  state.versions = [latest, old];
  await page.goto(path);
  await page.getByRole('button', {name: /Tài liệu tải xuống/}).click();
  await page.getByLabel('Nội dung', {exact: true}).fill('Chỉnh sửa chưa lưu');
  const currentDownload = page.waitForEvent('download');
  await page.getByRole('button', {name: 'Tải phiên bản hiện hành'}).click();
  const current = await currentDownload;
  expect(current.suggestedFilename()).toBe(`knowledge-${id}-v2.txt`);
  expect(await readFile(await current.path(), 'utf8')).toBe(latest.content);

  await page.getByRole('button', {name: 'Xem lịch sử phiên bản'}).click();
  await page
    .getByText('Phiên bản 1 · Tài liệu tải xuống', {exact: true})
    .click();
  const historicalDownload = page.waitForEvent('download');
  await page
    .getByRole('button', {name: 'Tải phiên bản 1', exact: true})
    .click();
  const historical = await historicalDownload;
  expect(historical.suggestedFilename()).toBe(`knowledge-${id}-v1.md`);
  expect(await readFile(await historical.path(), 'utf8')).toBe(old.content);
  expect(state.writes).toHaveLength(0);
});
