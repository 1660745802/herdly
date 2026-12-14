                                scrollRows = gridRows,
                                onScrollRows = { target ->
                                    // A drag is the reader taking the page. Follow stops the moment
                                    // the finger moves, and where they land becomes the anchor that
                                    // every later snapshot is measured against.
                                    val bottom = bottomRow()
                                    val clamped = target.coerceIn(0f, gridMaxScroll.coerceAtLeast(0f))
                                    gridRows = clamped
                                    anchorRows = (bottom - clamped).coerceAtLeast(0f)
                                    if (clamped <= 1f) {
                                        // Holding at the top is the one signal that the reader wants
                                        // what is above it. The request is idempotent and guarded by
                                        // the view model, so asking on every frame of a held drag
                                        // costs one read, not one per frame.
                                        onLoadMoreHistory()
                                    }
                                    if (kotlin.math.abs(clamped - bottom) <= 1f) {
                                        stickToBottom = true
                                        unseenOutput = false
                                        anchorRows = 0f
                                    } else if (stickToBottom) {
                                        stickToBottom = false
                                    }
                                },
