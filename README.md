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

## Planned Features

- Chat-based interaction with AI coding agents
- Integrated terminal with seamless view switching
- Session and workspace management
- Native Android notifications
- Native IME support
- SSH connectivity, with an optional host control service if needed

See the [product and host direction](docs/direction.md) for the first release scope and the criteria for adding a host service.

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
