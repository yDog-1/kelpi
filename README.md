# Kelpi

A native Android client for herdr-core with a chat-first
interface and integrated terminal.

> [!IMPORTANT]
> Kelpi is in early development and is not yet ready for use.

## Overview

Kelpi brings your remote AI coding agents to Android,
providing a mobile-friendly chat interface while retaining
access to the underlying terminal.

Built with Kotlin and Jetpack Compose, Kelpi connects to
herdr-core over SSH using herdr-kt.

## Product priorities

The one-host baseline connects over SSH and provides structured chat for one configured Pi terminal. To open existing Core terminals, use a build with the optional terminal renderer enabled.

The [next milestone](docs/roadmap.md#4-built-in-core-coverage) prioritizes switching between live Pi chats and exposing built-in herdr-core terminal operations. Herdr App layout interoperability and past Pi conversations are separate work. See the [product direction](docs/direction.md) for the scope and criteria for adding a host service.

## Technology Stack

- Kotlin
- Jetpack Compose
- [herdr-kt](https://github.com/yDog-1/herdr-kt)

## Naming

Kelpi is named after the Australian Kelpie, a herding dog
known for its intelligence and agility.

The name follows the naming convention of herdr by dropping
the final "e" from "Kelpie".

## License

Licensed under the [Apache License 2.0](LICENSE).
