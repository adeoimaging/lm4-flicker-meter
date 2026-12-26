# LM4 Flicker Meter

[Русская версия](README.ru.md)

A free Android app (8.0 and later) that connects to the **Opple Light Master IV** over Bluetooth and measures lamp flicker:

- modulation depth, frequency and flicker index;
- pulsation factor (components up to 300 Hz);
- the IEEE 1789 risk zone;
- the brightness waveform, plus lux and colour temperature.

There are no ads and no accounts, and the app does not use the internet. The interface is in English and Russian.
It is an unofficial app and is not affiliated with Opple.

## Install

Download the APK from the **Releases** page and open it on your phone. Android will ask you to allow installing apps from this source.

## How to measure

1. Close the Opple app: the meter accepts only one connection.
2. Push the inner part of the meter out so that the LED flashes slowly, then tap **Connect the meter**.
3. Point the sensor at the lamp. 300–3000 lx works best.
4. Tap **Measure flicker**.

If something goes wrong, open ⋮ → **Send the log** and attach the text to an issue. It contains the phone model, the connection events and the raw sensor samples.

## How it differs from the Opple app

- Sensor noise is removed from the signal. In weak light, noise alone makes a perfectly steady lamp read about 8% with Opple's formula.
- Overload and lack of light are reported as an unreliable measurement.
- The frequency is interpolated, and false frequencies caused by ripple above 20 kHz are recognised.

## Limits

- The meter's exact sampling rate is not documented, so the frequency may be off by about 5%. Check it with an incandescent lamp on mains power (100 or 120 Hz) and adjust it in ⋮ → **Frequency correction**.
- This is not a certified measuring instrument.

## Build

Open the folder in Android Studio and press Run. Unit tests: `gradlew test`.

A signed release needs a `keystore.properties` file with `storeFile`, `storePassword`, `keyAlias` and `keyPassword`. Never commit it or the key.

## Credits

The meter protocol was worked out by [opple-bridge](https://github.com/gabrielebaudo/opple-bridge) and [lightmeter](https://github.com/maaad/lightmeter). See [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md).
