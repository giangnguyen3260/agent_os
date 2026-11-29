import {expect, test} from '@playwright/test';

const org = '77777777-7777-4777-8777-777777777777';
const team = '75000000-0000-4000-8000-000000000001';
const mission = '75000000-0000-4000-8000-000000000002';
const id = '75000000-0000-4000-8000-000000000003';
const path = `/workspace/${org}/memory`;
const base = `/api/v1/organizations/${org}/memory`;
const initial = {
  id,
  scope: 'MISSION',
  teamId: team,
  missionId: mission,
  taskId: null,
  agentId: null,
  revision: 1,
  archived: false,
  content: 'Nội dung mẫu',
};

async function mock(page, options = {}) {
  const state = {
    entry: null,
    versions: [],
    writes: [],
    queries: [],
    policy: {archivedDays: null, revision: 0, cleanupEnabled: false},
    policyUpdates: [],
    ...options,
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
    if (url.pathname === `/api/v1/auth/workspaces/${org}`) {
      return reply({id: org, role: 'ADMIN', name: 'Demo workspace'});
    }
    if (url.pathname.endsWith('/csrf')) {
      return reply({headerName: 'X-CSRF-TOKEN', token: 'memory-fixture'});
    }
    if (!url.pathname.startsWith(base)) return route.fulfill({status: 404});
    if (state.status) return route.fulfill({status: state.status});
    if (url.pathname === `${base}/retention`) {
      if (method === 'GET') return reply(state.policy);
      expect(request.headers()['x-csrf-token']).toBe('memory-fixture');
      const update = request.postDataJSON();
      state.policyUpdates.push(update);
      if (update.expectedRevision !== state.policy.revision)
        return route.fulfill({status: 409});
      state.policy = {
        ...state.policy,
        archivedDays: update.archivedDays,
        revision: state.policy.revision + 1,
      };
      return reply(state.policy);
    }
    if (method === 'GET' && url.pathname.endsWith('/versions'))
      return reply(state.versions);
    if (method === 'GET' && url.pathname === base) {
      const params = Object.fromEntries(url.searchParams);
      state.queries.push(params);
      if (state.pages) return reply(params.after ? [] : state.pages);
      return reply(
        state.entry &&
          !state.entry.archived &&
          (!params.scope || params.scope === state.entry.scope)
          ? [state.entry]
          : [],
      );
    }
    if (method === 'GET') return reply(state.entry);
    const body = method === 'DELETE' ? null : request.postDataJSON();
    state.writes.push({
      method,
      body,
      revision: url.searchParams.get('expectedRevision'),
    });
    expect(request.headers()['x-csrf-token']).toBe('memory-fixture');
    if (state.conflict) {
      state.conflict = false;
      state.entry = {
        ...state.entry,
        revision: 2,
        content: 'Nội dung từ phiên khác',
      };
      return route.fulfill({status: 409});
    }
    state.entry =
      method === 'POST'
        ? {...initial, ...body}
        : {
            ...state.entry,
            revision: state.entry.revision + 1,
            archived: method === 'DELETE',
            content: body?.content ?? state.entry.content,
          };
    state.versions.unshift({
      revision: state.entry.revision,
      content: state.entry.content,
      actorId: org,
    });
    if (state.drop) {
      state.drop = false;
      return route.abort('failed');
    }
    return reply(state.entry);
  });
  return state;
}

test('admin creates scoped Memory, edits, reads history and archives', async ({
  page,
}) => {
  const state = await mock(page);
  await page.goto(`/workspace/${org}`);
  await page.getByRole('link', {name: 'Quản lý Memory'}).click();
  await expect(page).toHaveURL(path);
  await page.getByLabel('Phạm vi bản ghi mới').selectOption('MISSION');
  await page.getByLabel('ID Đội').fill(team);
  await page.getByLabel('Nội dung bản ghi mới').fill('<b>Nội dung mới</b>');
  const create = page.getByRole('button', {name: 'Tạo bản ghi', exact: true});
  await expect(create).toBeDisabled();
  await page.getByLabel('ID Mission').fill(mission);
  await create.click();
  await expect(
    page.getByRole('heading', {name: 'Chi tiết bản ghi'}),
  ).toBeVisible();
  expect(state.writes[0].body).toEqual({
    scope: 'MISSION',
    teamId: team,
    missionId: mission,
    content: '<b>Nội dung mới</b>',
  });

  await page.getByLabel('Lọc theo phạm vi').selectOption('MISSION');
  await expect(
    page.getByText('<b>Nội dung mới</b>', {exact: true}),
  ).toBeVisible();
  expect(state.queries.at(-1)).toEqual({scope: 'MISSION'});
  await page.getByLabel('Nội dung hiện tại').fill('Phiên bản mới');
  await page
    .getByRole('button', {name: 'Lưu phiên bản mới', exact: true})
    .click();
  await expect(page.getByRole('status')).toHaveText('Đã lưu phiên bản mới.');
  expect(state.writes[1].body).toEqual({
    expectedRevision: 1,
    content: 'Phiên bản mới',
  });

  await page.getByRole('button', {name: 'Xem lịch sử phiên bản'}).click();
  await page.locator('summary').filter({hasText: 'Phiên bản 1'}).click();
  await expect(
    page.locator('details').getByText('<b>Nội dung mới</b>', {exact: true}),
  ).toBeVisible();

  const archive = page.getByRole('button', {name: 'Lưu trữ', exact: true});
  await expect(archive).toBeDisabled();
  await page.getByLabel('Xác nhận lưu trữ bản ghi này').check();
  await archive.click();
  await expect(
    page.getByText('Đã lưu trữ bản ghi.', {exact: true}),
  ).toBeVisible();
  await expect(
    page.getByText('Chưa có bản ghi đang dùng trong phạm vi này.'),
  ).toBeVisible();
  expect(state.writes[2].revision).toBe('2');
  expect(
    await page.evaluate(
      () => document.documentElement.scrollWidth <= innerWidth,
    ),
  ).toBe(true);
});

test('stale and lost edit responses require reloading before another mutation', async ({
  page,
}) => {
  const state = await mock(page, {entry: initial, conflict: true});
  await page.goto(path);
  await page.getByRole('button', {name: /Nội dung mẫu/}).click();
  const content = page.getByLabel('Nội dung hiện tại');
  const save = page.getByRole('button', {name: 'Lưu phiên bản mới'});
  const reload = page.getByRole('button', {
    name: 'Tải lại bản ghi',
    exact: true,
  });
  await content.fill('Sửa từ phiên cũ');
  await save.click();
  await expect(page.getByRole('alert')).toContainText('Bản ghi đã thay đổi');
  await expect(save).toBeDisabled();
  await reload.click();
  await expect(content).toHaveValue('Nội dung từ phiên khác');

  state.drop = true;
  await content.fill('Đã được ghi ở máy chủ');
  await save.click();
  await expect(page.getByRole('alert')).toContainText('Chưa xác định kết quả');
  await expect(save).toBeDisabled();
  await reload.click();
  await expect(content).toHaveValue('Đã được ghi ở máy chủ');
  expect(state.writes).toHaveLength(2);
  expect(state.writes[1].body.expectedRevision).toBe(2);

  state.status = 403;
  await reload.click();
  await expect(page.getByRole('alert')).toContainText('quyền quản trị viên');
  await expect(
    page.getByRole('heading', {name: 'Chi tiết bản ghi'}),
  ).toHaveCount(0);
  await expect(page.getByRole('heading', {name: 'Tạo bản ghi'})).toHaveCount(0);
});

test('list paging uses the last record ID and handles an empty final page', async ({
  page,
}) => {
  const pages = Array.from({length: 50}, (_, index) => ({
    ...initial,
    id: `75000000-0000-4000-8000-${String(index).padStart(12, '0')}`,
  }));
  const state = await mock(page, {pages});
  await page.goto(path);
  const more = page.getByRole('button', {name: 'Xem thêm bản ghi'});
  await more.click();
  await expect(more).toHaveCount(0);
  await expect(page.getByRole('button', {name: /Nội dung mẫu/})).toHaveCount(
    50,
  );
  expect(state.queries.at(-1)).toEqual({after: pages.at(-1).id});
});

test('disabled Memory displays availability feedback without showing private controls', async ({
  page,
}) => {
  await mock(page, {status: 404});
  await page.goto(path);
  await expect(page.getByRole('alert')).toContainText('Memory chưa được bật');
  await expect(page.getByRole('heading', {name: 'Tạo bản ghi'})).toHaveCount(0);
});

test('retention needs confirmation and reloads after a stale policy revision', async ({
  page,
}) => {
  const state = await mock(page);
  await page.goto(path);
  const open = page.getByRole('button', {name: 'Xem chính sách lưu giữ'});
  await open.click();
  await expect(
    page.getByText('Máy chủ đang tắt tác vụ dọn dẹp tự động.'),
  ).toBeVisible();
  const days = page.getByLabel('Số ngày giữ bản ghi đã lưu trữ');
  const save = page.getByRole('button', {name: 'Lưu chính sách', exact: true});
  const confirm = page.getByLabel('Tôi xác nhận xóa vĩnh viễn');
  await days.fill('30');
  await expect(save).toBeDisabled();
  await confirm.check();
  await save.click();
  await expect(
    page.getByText('Thời hạn hiện tại: 30 ngày kể từ lúc lưu trữ.'),
  ).toBeVisible();
  expect(state.policyUpdates).toEqual([
    {archivedDays: 30, expectedRevision: 0},
  ]);

  state.policy = {...state.policy, archivedDays: 60, revision: 2};
  await days.fill('10');
  await confirm.check();
  await save.click();
  await expect(page.getByRole('alert')).toContainText('Tải lại chính sách');
  await expect(save).toHaveCount(0);
  await open.click();
  await expect(days).toHaveValue('60');
  await days.fill('');
  await save.click();
  await expect(
    page.getByText('Đang giữ bản ghi đã lưu trữ vô thời hạn.'),
  ).toBeVisible();
  expect(state.policyUpdates.at(-1)).toEqual({
    archivedDays: null,
    expectedRevision: 2,
  });
});
