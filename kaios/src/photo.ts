// A picked picture, made small enough to send and stripped of what the camera wrote into it: drawing it again and
// saving that keeps the pixels, turned the right way up, and none of the EXIF data (place, time, phone).

/** Enough to look at anywhere, and small enough for a weak processor and a slow line. */
export const LONGEST_SIDE = 1600;
const MAX_INPUT_BYTES = 30 * 1024 * 1024;
const MAX_INPUT_PIXELS = 40_000_000;

export interface Photo {
  blob: Blob;
  width: number;
  height: number;
}

export async function preparePhoto(
  file: Blob,
  limits: { size: number | null; width: number | null; height: number | null } = { size: null, width: null, height: null },
): Promise<Photo> {
  if (file.size > MAX_INPUT_BYTES) throw new Error("Too large to send from this phone.");
  const picture = await createImageBitmap(file).catch(() => {
    throw new Error("This phone can't read that picture.");
  });
  try {
    if (picture.width * picture.height > MAX_INPUT_PIXELS) throw new Error("Too large to send from this phone.");
    let scale = Math.min(
      1,
      LONGEST_SIDE / Math.max(picture.width, picture.height),
      (limits.width ?? Infinity) / picture.width,
      (limits.height ?? Infinity) / picture.height,
    );
    let quality = 0.82;
    for (let attempt = 0; attempt < 6; attempt++) {
      const canvas = document.createElement("canvas");
      canvas.width = Math.max(1, Math.floor(picture.width * scale));
      canvas.height = Math.max(1, Math.floor(picture.height * scale));
      const context = canvas.getContext("2d")!;
      // JPEG has no transparency, which would come out black.
      context.fillStyle = "#fff";
      context.fillRect(0, 0, canvas.width, canvas.height);
      context.drawImage(picture, 0, 0, canvas.width, canvas.height);
      const blob = await new Promise<Blob | null>((resolve) => canvas.toBlob(resolve, "image/jpeg", quality));
      if (!blob) break;
      if (!limits.size || blob.size <= limits.size) return { blob, width: canvas.width, height: canvas.height };
      // A network with a low limit: rougher first, then smaller.
      if (quality > 0.6) quality = 0.6;
      else scale *= 0.7;
    }
    throw new Error("Too large for this network.");
  } finally {
    picture.close();
  }
}
