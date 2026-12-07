import {test,expect} from '@playwright/test';
const org='95190000-0000-4000-8000-000000000001',run='95190000-0000-4000-8000-000000000002';
async function mock(page,override={}){
 const state={denied:false,mutations:[]};await page.route('**/api/v1/**',async route=>{
 const url=new URL(route.request().url());if(route.request().method()!=='GET')state.mutations.push(route.request().method());let data;
 if(url.pathname.endsWith('/session'))data={id:org,email:'fixture@example.test',displayName:'Admin'};
 else if(url.pathname.includes('/auth/workspaces/')){if(state.denied)return route.fulfill({status:403});data={id:org,role:'ADMIN'};}
 else if(url.pathname.endsWith('/execution-runs/'+run)) data={id:run,teamId:'95190000-0000-4000-8000-000000000003',missionId:'95190000-0000-4000-8000-000000000004',taskId:'95190000-0000-4000-8000-000000000005',status:override.runStatus??'BLOCKED',revision:'0',waitReason:null,attempts:override.attempts??[],toolEffects:override.toolEffects,dispatches:override.dispatches ?? ['QUEUED','CLAIMED','UNKNOWN','FINISHED'].map((state,i)=>({id:'95190000-0000-4000-8000-00000000001'+i,state,sourceRevision:String(i),createdAt:'2026-11-23T00:00:00Z',handedOff:state!=='QUEUED'})),accounting:override.omitAccounting ? undefined : {settledMicrousd:'9007199254740993',heldMicrousd:'10',unknownMicrousd:'1000000',unresolvedReservations:'2',inputTokens:'123',outputTokens:'45',...override}};
 else return route.fulfill({status:404});return route.fulfill({json:{data}});
 });await page.goto(`/workspace/${org}/execution-runs/${run}`);return state;
}

test('shows queue claim unknown and finished as command states',async({page})=>{
 await mock(page);const recovery=page.getByRole('link',{name:'Kiểm tra khả năng chuẩn bị lại Run',exact:true});await expect(recovery).toHaveCount(1);await expect(recovery).toHaveAttribute('href',`/workspace/${org}/execution-runs/${run}/unsent-recovery`);await expect(page.getByRole('heading',{name:'100 lệnh Start gần nhất',exact:true})).toBeVisible();await expect(page.locator('article')).toHaveCount(4);await expect(page.getByText('Chưa xác định được kết quả. Kiểm tra với nhà cung cấp trước khi gửi yêu cầu mới để tránh chạy trùng.',{exact:true})).toBeVisible();await expect(page.getByText(/FINISHED biểu thị lệnh đã kết thúc xử lý/)).toBeVisible();await expect(page.getByRole('link',{name:'Khởi chạy Task',exact:true})).toHaveCount(0);
});
test('Run exposes mission controls and provider lookup for an uncertain dispatch', async ({page}) => {
  await mock(page);
  await expect(page.getByRole('link', {name: 'Điều khiển thực thi Mission', exact: true})).toHaveAttribute(
    'href', `/workspace/${org}/teams/95190000-0000-4000-8000-000000000003/missions/95190000-0000-4000-8000-000000000004/execution-controls`,
  );
  await expect(page.getByText(/X-Client-Request-Id/)).toBeVisible();
  await expect(page.getByText('Tổng chi phí và token còn có thể thay đổi sau khi đối soát.')).toBeVisible();
});
test('distinguishes claimed requests before and after handoff', async ({page}) => {
  const dispatch = {state:'CLAIMED', sourceRevision:'1', createdAt:'2026-11-23T00:00:00Z'};
  await mock(page, {dispatches: [
    {...dispatch, id:'95190000-0000-4000-8000-000000000010', handedOff:false},
    {...dispatch, id:'95190000-0000-4000-8000-000000000011', handedOff:true},
  ]});
  await expect(page.getByText('Worker đã nhận lệnh. Chưa đến bước gửi yêu cầu.', {exact:true})).toBeVisible();
  await expect(page.getByText('Worker đã chuyển yêu cầu sang bước gửi. Đang chờ kết quả.', {exact:true})).toBeVisible();
});
test('shows an unresolved attempt at the top of a blocked Run', async ({page}) => {
  await mock(page, {
    dispatches: [],
    attempts: [{id:'95190000-0000-4000-8000-000000000010', number:1, status:'UNKNOWN'}],
  });
  await expect(page.getByRole('status').filter({hasText:'Run đang chờ đối soát kết quả với nhà cung cấp.'})).toBeVisible();
});
test('unknown dispatch vocabulary fails closed',async({page})=>{
 await mock(page,{dispatches:[{id:'95190000-0000-4000-8000-000000000010',state:'SUCCESS',sourceRevision:'1',createdAt:'2026-11-23T00:00:00Z',handedOff:true}]});await expect(page.getByRole('heading',{name:'100 lệnh Start gần nhất',exact:true})).toHaveCount(0);
});
test('revocation clears dispatch history on focus',async({page})=>{
 const state=await mock(page);await expect(page.locator('article')).toHaveCount(4);state.denied=true;await page.evaluate(()=>window.dispatchEvent(new Event('focus')));await expect(page.locator('article')).toHaveCount(0);
});

const effect={id:'95190000-0000-4000-8000-000000000020',attemptId:'95190000-0000-4000-8000-000000000021',tool:'text.metrics',version:1,inputSha256:'a'.repeat(64),utf8Bytes:12,codePoints:12,lines:1,recordedAt:'2026-11-24T00:00:00Z',actualMicrousd:'0'};
test('recorded tool metrics are separate from accepted Run output and erased on denial',async({page})=>{const state=await mock(page,{toolEffects:[effect]});await expect(page.getByRole('heading',{name:'100 kết quả Tool gần nhất',exact:true})).toBeVisible();await expect(page.getByText('12 byte UTF-8 · 12 ký tự Unicode · 1 dòng',{exact:true})).toBeVisible();state.denied=true;await page.evaluate(()=>window.dispatchEvent(new Event('focus')));await expect(page.getByRole('heading',{name:'100 kết quả Tool gần nhất',exact:true})).toHaveCount(0);});
test('recorded Tool effect links to its visible Attempt', async ({page}) => {
  await mock(page, {toolEffects: [effect], attempts: [{id: effect.attemptId, number: 1, status: 'SUCCEEDED', reconciledAt: '2026-11-24T00:01:00Z'}]});
  const anchor = 'attempt-' + effect.attemptId;
  await page.getByRole('button', {name: 'Attempt ' + effect.attemptId, exact: true}).click();
  await expect(page.locator('#' + anchor)).toBeFocused();
  await expect(page.locator('#' + anchor)).toContainText('Đã đối soát lúc 2026-11-24T00:01:00Z');
  await expect(page.getByRole('link', {name: 'Về Mission', exact: true})).toHaveAttribute(
    'href', `/workspace/${org}/teams/95190000-0000-4000-8000-000000000003/missions/95190000-0000-4000-8000-000000000004/workspace`,
  );
});
test('malformed tool counts fail closed',async({page})=>{await mock(page,{toolEffects:[{...effect,codePoints:99999}]});await expect(page.getByRole('heading',{name:'100 kết quả Tool gần nhất',exact:true})).toHaveCount(0);});

for(const runStatus of ['CREATED','COMPLETED'])test(`historical receipt lookup remains reachable for ${runStatus}`,async({page})=>{const s=await mock(page,{runStatus});const link=page.getByRole('link',{name:'Tra cứu biên nhận chuẩn bị Run',exact:true});await expect(link).toHaveCount(1);await expect(link).toHaveAttribute('href',`/workspace/${org}/execution-runs/${run}/unsent-recovery`);await expect(page.getByRole('link',{name:'Kiểm tra khả năng chuẩn bị lại Run',exact:true})).toHaveCount(0);await link.click();await expect(page).toHaveURL(new RegExp(`/execution-runs/${run}/unsent-recovery$`));await expect(page.getByRole('heading',{name:'Tra cứu biên nhận đã lưu',exact:true})).toBeVisible();expect(s.mutations).toHaveLength(0);});

test('Run shows when accounting data is unavailable', async ({page}) => {
  await mock(page, {omitAccounting: true});
  await expect(page.getByText('Chưa có dữ liệu chi phí và token cho Run này.')).toBeVisible();
  await expect(page.getByText(/Đã đối soát:.*USD/)).toHaveCount(0);
});

test('Run distinguishes absent token usage from recorded zero tokens', async ({page}) => {
  await mock(page, {hasRecordedUsage: false, inputTokens: '0', outputTokens: '0'});
  await expect(page.getByText('Chưa ghi nhận số token cho Run này.')).toBeVisible();
  await expect(page.getByText(/Input token:/)).toHaveCount(0);
  await expect(page.getByText(/Đã đối soát:.*USD/)).toBeVisible();
  await page.unroute('**/api/v1/**');
  await mock(page, {hasRecordedUsage: true, inputTokens: '0', outputTokens: '0'});
  await expect(page.getByText('Input token: 0 · Output token: 0')).toBeVisible();
});
