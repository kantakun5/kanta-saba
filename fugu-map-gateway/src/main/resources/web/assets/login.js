const ERROR_MESSAGES = Object.freeze({
  unlinked: 'Discord アカウントに Minecraft アカウントが紐付けられていません。ゲーム内で連携を完了してから再度ログインしてください。',
  not_linked: 'Discord アカウントに Minecraft アカウントが紐付けられていません。ゲーム内で連携を完了してから再度ログインしてください。',
  not_in_guild: '対象 Discord サーバーへの参加が確認できませんでした。サーバー参加後に再度お試しください。',
  not_guild_member: '対象 Discord サーバーへの参加が確認できませんでした。サーバー参加後に再度お試しください。',
  guild_forbidden: '対象 Discord サーバーへの参加が確認できませんでした。サーバー参加後に再度お試しください。',
  banned: '現在 Minecraft サーバーの BAN 対象となっているため、Web マップを利用できません。',
  mc_banned: '現在 Minecraft サーバーの BAN 対象となっているため、Web マップを利用できません。',
  revoked: 'セッションが失効しました（ログアウト・連携解除・権限変更等）。再度 Discord でログインしてください。',
  session_revoked: 'セッションが失効しました。再度 Discord でログインしてください。',
  expired: 'ログインセッションの有効期限が切れました。再度 Discord でログインしてください。',
  session_expired: 'ログインセッションの有効期限が切れました。再度 Discord でログインしてください。',
  unauthorized: '閲覧にはメンバーログインが必要です。Discord でログインしてください。',
  paper_unavailable: 'Minecraft サーバー本体と通信できませんでした（Paper 接続断）。しばらく待ってから再試行してください。',
  paper_disconnected: 'Minecraft サーバー本体と通信できませんでした（Paper 接続断）。しばらく待ってから再試行してください。',
  upstream_unavailable: '認証サーバーへの接続確認ができませんでした。しばらく待ってから再試行してください。',
  rate_limited: '短時間にログイン試行が集中しました。1 分ほど待ってから再度お試しください。',
  invalid_state: '認証状態の検証に失敗しました。もう一度ログインボタンを押してください。',
  oauth_failed: 'Discord 認証に失敗しました。時間をおいて再度お試しください。',
  oauth_denied: 'Discord 認証がキャンセルされました。',
  forbidden: 'アクセス権限がありません。サーバー内の在籍・連携状態をご確認ください。'
});

function initLoginGate() {
  const params = new URLSearchParams(window.location.search);
  const rawCode = params.get('error');
  const banner = document.getElementById('login-error');
  if (!banner || !rawCode) {
    return;
  }
  const code = rawCode.trim().toLowerCase();
  const message = Object.prototype.hasOwnProperty.call(ERROR_MESSAGES, code)
    ? ERROR_MESSAGES[code]
    : `ログインに失敗しました（コード: ${code.slice(0, 48)}）。再度お試しください。`;
  banner.textContent = message;
  banner.hidden = false;
}

initLoginGate();
