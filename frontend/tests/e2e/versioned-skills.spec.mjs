import {expect, test} from '@playwright/test';

test('publishing a Skill version leaves the assigned revision pinned', async ({
  page,
}) => {
  const org = '77777777-7777-4777-8777-777777777777';
  const agent = 'a0000000-0000-4000-8000-000000000001';
  const id = 'b0000000-0000-4000-8000-000000000001';
  const base = `/api/v1/organizations/${org}/skills`;
  let skill;
  let versions = [];
  let pinned = 0;
  await page.route('**/api/v1/**', async route => {
    const request = route.request();
    const {pathname} = new URL(request.url());
    const method = request.method();
    const reply = data => route.fulfill({json: {data}});
    if (pathname.endsWith('/session'))
      return reply({
        id: org,
        email: 'admin@example.test',
        displayName: 'Admin',
      });
    if (pathname.endsWith('/csrf'))
      return reply({headerName: 'X-CSRF-TOKEN', token: 'fixture'});
    if (method !== 'GET')
      expect(request.headers()['x-csrf-token']).toBe('fixture');
    if (pathname === base && method === 'GET')
      return reply(skill ? [skill] : []);
    if (pathname === base && method === 'POST') {
      const {name, instructions} = request.postDataJSON();
      skill = {id, name, revision: 1};
      versions = [{revision: 1, instructions}];
      return reply(skill);
    }
    if (pathname === `${base}/${id}/versions` && method === 'GET')
      return reply(versions);
    if (pathname === `${base}/${id}/versions` && method === 'POST') {
      const {expectedRevision, instructions} = request.postDataJSON();
      expect(expectedRevision).toBe(skill.revision);
      const version = {revision: ++skill.revision, instructions};
      versions.unshift(version);
      return reply(version);
    }
    if (pathname === `${base}/agents/${agent}`)
      return reply(
        pinned ? [{skillId: id, name: skill.name, revision: pinned}] : [],
      );
    if (pathname === `${base}/agents/${agent}/${id}` && method === 'PUT') {
      const {expectedRevision, revision} = request.postDataJSON();
      expect(expectedRevision).toBe(pinned);
      pinned = revision;
      return route.fulfill({status: 204});
    }
    return route.fulfill({status: 404});
  });
  await page.goto(`/workspace/${org}/skills`);
  await page.getByLabel('Tên Skill').fill('Kiểm tra yêu cầu');
  await page.getByLabel('Hướng dẫn').fill('Đọc yêu cầu v1');
  await page.getByRole('button', {name: 'Lưu Skill', exact: true}).click();
  await page.getByLabel('ID Agent').fill(agent);
  await page.getByRole('button', {name: 'Xem Skill của Agent'}).click();
  await page.getByRole('button', {name: 'Gán phiên bản 1'}).click();
  await expect(
    page.getByText('Kiểm tra yêu cầu · Phiên bản 1', {exact: true}),
  ).toBeVisible();
  await page.getByLabel('Hướng dẫn').fill('Đọc yêu cầu v2');
  await page.getByRole('button', {name: 'Lưu phiên bản mới'}).click();
  await expect(page.getByText('Phiên bản hiện hành 2')).toBeVisible();
  await expect(
    page.getByText('Kiểm tra yêu cầu · Phiên bản 1', {exact: true}),
  ).toBeVisible();
  await page.getByRole('button', {name: 'Gán phiên bản 2'}).click();
  await expect(
    page.getByText('Kiểm tra yêu cầu · Phiên bản 2', {exact: true}),
  ).toBeVisible();
});
