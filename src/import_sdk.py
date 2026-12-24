from zipfile import ZipFile
from io import BytesIO
from pathlib import Path
with ZipFile("samsung-health-sensor-sdk-v1.4.1.zip") as z:
 with ZipFile(BytesIO(z.read("1.4.1/libs/samsung-health-sensor-api-1.4.1.aar"))) as aar:
  Path("sensor.jar").write_bytes(aar.read("classes.jar"))
Path("dex").mkdir(exist_ok=True)
