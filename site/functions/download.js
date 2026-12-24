// /download: sends the visitor straight to the APK of the newest release. The tag comes from the redirect
// of releases/latest, so nothing here changes with a new version. On any doubt the release page opens.
const REPO = 'https://github.com/thejohnd0e/eaglet/releases';

export async function onRequestGet() {
  let target = `${REPO}/latest`;
  try {
    const latest = await fetch(target, { redirect: 'manual', cf: { cacheTtl: 300 } });
    const tag = /\/releases\/tag\/v([0-9][0-9A-Za-z.-]*)$/.exec(latest.headers.get('location') || '');
    if (tag) {
      const apk = `${REPO}/download/v${tag[1]}/Eaglet-${tag[1]}.apk`;
      const check = await fetch(apk, { method: 'HEAD', redirect: 'manual' });
      if (check.status === 302 || check.status === 200) target = apk;
    }
  } catch (e) {
    // GitHub did not answer: the release page below
  }
  return new Response(null, { status: 302, headers: { location: target, 'cache-control': 'no-store' } });
}
