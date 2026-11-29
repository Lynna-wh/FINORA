import JSZip from 'jszip';

const androidRawFiles = import.meta.glob('/android/**/*', {
  query: '?raw',
  import: 'default',
});

/**
 * Bundles the complete native Kotlin/Jetpack Compose Android project (/android)
 * into an exportable ZIP archive completely offline in the browser.
 */
export async function downloadAndroidSourceZip(): Promise<void> {
  const zip = new JSZip();
  const entries = Object.entries(androidRawFiles);

  for (const [path, loader] of entries) {
    const content = (await loader()) as string;
    const relativePath = path.replace(/^\/android\//, 'FINORA-Android/');
    zip.file(relativePath, content);
  }

  const blob = await zip.generateAsync({ type: 'blob' });
  const url = URL.createObjectURL(blob);
  const a = document.createElement('a');
  a.href = url;
  a.download = 'finora-android-source.zip';
  a.click();
  setTimeout(() => URL.revokeObjectURL(url), 1500);
}
