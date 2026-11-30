import JSZip from 'jszip';

const androidRawFiles = import.meta.glob(['/android/**/*', '!/android/**/*.jar'], {
  query: '?raw',
  import: 'default',
});

const androidBinaryUrls = import.meta.glob('/android/**/*.jar', {
  query: '?url',
  import: 'default',
});

/**
 * Bundles the complete native Kotlin/Jetpack Compose Android project (/android)
 * into an exportable ZIP archive completely offline in the browser.
 */
export async function downloadAndroidSourceZip(): Promise<void> {
  const zip = new JSZip();

  for (const [path, loader] of Object.entries(androidRawFiles)) {
    const content = (await loader()) as string;
    const relativePath = path.replace(/^\/android\//, 'FINORA-Android/');
    zip.file(relativePath, content);
  }

  for (const [path, loader] of Object.entries(androidBinaryUrls)) {
    const url = (await loader()) as string;
    const res = await fetch(url);
    const buf = await res.arrayBuffer();
    const relativePath = path.replace(/^\/android\//, 'FINORA-Android/');
    zip.file(relativePath, buf);
  }

  const blob = await zip.generateAsync({ type: 'blob' });
  const url = URL.createObjectURL(blob);
  const a = document.createElement('a');
  a.href = url;
  a.download = 'finora-android-source.zip';
  a.click();
  setTimeout(() => URL.revokeObjectURL(url), 1500);
}
